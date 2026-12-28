package com.github.gekomad.smartClient4s.cache.memcached

import cats.effect.IO
import com.github.gekomad.smartClient4s.cache.CacheTrait
import com.github.gekomad.smartClient4s.model.{FEcontext, MemcachedConf, PropertiesSmartClient4s}
import io.circe.{Decoder, Encoder, Printer}
import io.circe.parser.decode
import java.io.IOException
import java.net.{InetSocketAddress, Socket}
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets.UTF_8
import java.security.MessageDigest
import java.time.{Instant, LocalTime, ZonedDateTime}
import java.util.{Base64, UUID}
import scala.annotation.tailrec
import scala.concurrent.duration.*
import scala.jdk.DurationConverters.*
import scala.util.Using

private[smartClient4s] final class MemcachedCache[K: Encoder, V: Encoder: Decoder](
  override val cacheName: Option[String],
  conf: MemcachedConf
) extends CacheTrait[K, V] {
  import MemcachedCache.*

  require(
    conf.memcachedUri.scheme.exists(_.value.toString.equalsIgnoreCase("memcached")) && conf.memcachedUri.authority.exists(_.userInfo.isEmpty) &&
      (conf.memcachedUri.path.isEmpty || conf.memcachedUri.path.renderString == "/") && conf.memcachedUri.query.isEmpty && conf.memcachedUri.fragment.isEmpty,
    "Expected a memcached://host[:port] URI"
  )
  private val host =
    conf.memcachedUri.host.map(_.value).filter(_.nonEmpty).getOrElse(throw new IllegalArgumentException("Expected a Memcached host"))
  private val port = conf.memcachedUri.port.getOrElse(11211)
  require(port > 0 && port <= 65535, "Memcached port must be between 1 and 65535")
  require(conf.maxSize.forall(_ >= 0), "maxSize must be non-negative")
  require(conf.expireAfterWrite.forall(_ >= Duration.Zero), "expireAfterWrite must be non-negative")

  private val printer       = Printer.noSpaces.copy(sortKeys = true)
  private val namespace     = s"smart-client4s:v1:${encodeDigest(digest(Encoder[Option[String]].apply(cacheName).noSpaces))}"
  private val generationKey = s"$namespace:generation"

  private final case class Entry(key: String, valuePrefix: String) {
    def unpack(value: String): Option[String] = Option.when(value.startsWith(valuePrefix))(value.drop(valuePrefix.length))
  }

  private def entry(prefix: String, key: K): Entry = {
    val bytes = digest(printer.print(Encoder[K].apply(key)))
    val id    = encodeDigest(bytes)
    val slot  = conf.maxSize.fold(id)(limit => s"$limit:${java.lang.Long.remainderUnsigned(ByteBuffer.wrap(bytes).getLong(), limit)}")
    Entry(s"$prefix:entry:$slot", s"$id:")
  }

  private def withConnection[A](operation: MemcachedConnection => A): IO[A] = IO.blocking {
    Using.resource(new Socket()) { socket =>
      socket.connect(new InetSocketAddress(host, port), timeoutMillis)
      socket.setSoTimeout(timeoutMillis)
      socket.setTcpNoDelay(true)
      operation(new MemcachedConnection(socket))
    }
  }

  private def withEntries[A](disabled: A)(operation: (MemcachedConnection, String) => A): IO[A] =
    if (conf.maxSize.contains(0L)) IO.pure(disabled)
    else
      withConnection { connection =>
        val generation = retryOnConflict("resolve cache namespace") {
          connection.get(generationKey) match {
            case Some(item) => Some(UUID.fromString(item.value).toString)
            case None =>
              val id = UUID.randomUUID().toString
              Option.when(connection.store(generationKey, id, 0, " ME"))(id)
          }
        }
        operation(connection, s"$namespace:$generation")
      }

  private def expiration(ttl: Option[FiniteDuration]): Option[Long] = {
    val untilClear = conf.clearScheduler.collect { case time: LocalTime =>
      val now   = ZonedDateTime.now()
      val today = now.toLocalDate.atTime(time).atZone(now.getZone)
      val next  = if (today.isAfter(now)) today else now.toLocalDate.plusDays(1).atTime(time).atZone(now.getZone)
      java.time.Duration.between(now, next).toScala
    }
    List(ttl, conf.expireAfterWrite, untilClear).flatten.minOption match {
      case None                                        => Some(0L)
      case Some(duration) if duration <= Duration.Zero => None
      case Some(duration) =>
        val seconds = duration.toSeconds + (if (duration.toNanos % 1000000000L == 0) 0 else 1)
        Some(if (seconds <= 30.days.toSeconds) seconds else Instant.now().getEpochSecond + seconds + 1)
    }
  }

  private def write(connection: MemcachedConnection, prefix: String, entry: Entry, expiration: Long)(update: Option[String] => V): Unit =
    retryOnConflict("write cache entry") {
      val existing = connection.get(entry.key)
      val value    = update(existing.flatMap(item => entry.unpack(item.value)))
      val stored   = entry.valuePrefix + Encoder[V].apply(value).noSpaces
      existing match {
        case Some(item) => Option.when(connection.store(entry.key, stored, expiration, s" C${item.cas}"))(())
        case None if connection.store(entry.key, stored, expiration, " ME") =>
          connection.increment(s"$prefix:added")
          Some(())
        case None => None
      }
    }

  private def remove(connection: MemcachedConnection, prefix: String, entry: Entry): Unit =
    retryOnConflict("delete cache entry") {
      connection.get(entry.key) match {
        case Some(item) if item.value.startsWith(entry.valuePrefix) =>
          if (connection.delete(entry.key, item.cas)) {
            connection.increment(s"$prefix:removed")
            Some(())
          } else None
        case _ => Some(())
      }
    }

  private def store(connection: MemcachedConnection, prefix: String, key: K, value: V, expires: Option[Long]): Unit =
    expires match {
      case Some(seconds) => write(connection, prefix, entry(prefix, key), seconds)(_ => value)
      case None          => remove(connection, prefix, entry(prefix, key))
    }

  override def get(key: K)(implicit feContext: Option[FEcontext]): IO[Option[V]] =
    withEntries[Option[V]](None) { (connection, prefix) =>
      val keyEntry = entry(prefix, key)
      connection.get(keyEntry.key).flatMap(item => keyEntry.unpack(item.value)).map(value => decode[V](value).fold(throw _, identity))
    }

  override def upSert(key: K, value: V)(implicit feContext: Option[FEcontext]): IO[Unit] = upSert(key, value, None)

  override def upSert(key: K, value: V, ttl: Option[FiniteDuration])(implicit feContext: Option[FEcontext]): IO[Unit] =
    withEntries(()) { (connection, prefix) => store(connection, prefix, key, value, expiration(ttl.orElse(conf.defaultTTL))) }

  override def upSert(map: Map[K, V], ttl: Option[FiniteDuration])(implicit
    feContext: Option[FEcontext],
    env: PropertiesSmartClient4s
  ): IO[Unit] =
    if (map.isEmpty) IO.unit
    else
      withEntries(()) { (connection, prefix) =>
        val expires = expiration(ttl.orElse(conf.defaultTTL))
        map.foreach { (key, value) => store(connection, prefix, key, value, expires) }
      }

  override def append[A](key: K, values: List[A], ttl: Option[FiniteDuration])(using ev: V <:< List[A])(implicit
    feContext: Option[FEcontext]
  ): IO[Unit] = withEntries(()) { (connection, prefix) =>
    val keyEntry = entry(prefix, key)
    expiration(ttl.orElse(conf.defaultTTL)) match {
      case Some(seconds) =>
        write(connection, prefix, keyEntry, seconds) { existing =>
          val current = existing.fold(List.empty[A])(value => ev(decode[V](value).fold(throw _, identity)))
          (current ++ values).distinct.asInstanceOf[V]
        }
      case None => remove(connection, prefix, keyEntry)
    }
  }

  override def delete(key: K)(implicit feContext: Option[FEcontext]): IO[Unit] = delete(List(key))

  override def delete(keys: Iterable[K])(implicit feContext: Option[FEcontext]): IO[Unit] =
    if (keys.isEmpty) IO.unit
    else withEntries(()) { (connection, prefix) => keys.foreach(key => remove(connection, prefix, entry(prefix, key))) }

  override def invalidate: IO[Unit] =
    if (conf.maxSize.contains(0L)) IO.unit
    else
      withConnection { connection =>
        if (!connection.store(generationKey, UUID.randomUUID().toString, 0))
          throw new IOException("Could not invalidate Memcached cache namespace")
      }

  override def clean: IO[Unit] = IO.unit // Memcached handles expiry on the server.

  override def estimatedSize: IO[Long] = withEntries(0L) { (connection, prefix) =>
    val added    = connection.get(s"$prefix:added").fold(0L)(_.value.toLong)
    val removed  = connection.get(s"$prefix:removed").fold(0L)(_.value.toLong)
    val estimate = math.max(0L, added - removed)
    conf.maxSize.fold(estimate)(math.min(estimate, _))
  }
}

private object MemcachedCache {
  val timeoutMillis = 2000

  def digest(value: String): Array[Byte]       = MessageDigest.getInstance("SHA-256").digest(value.getBytes(UTF_8))
  def encodeDigest(bytes: Array[Byte]): String = Base64.getUrlEncoder.withoutPadding().encodeToString(bytes)

  def retryOnConflict[A](operation: String)(attempt: => Option[A]): A = {
    @tailrec
    def loop(remaining: Int): A = attempt match {
      case Some(result)          => result
      case None if remaining > 0 => loop(remaining - 1)
      case None                  => throw new IOException(s"Could not $operation after repeated Memcached conflicts")
    }
    loop(8)
  }
}
