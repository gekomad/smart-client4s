package com.github.gekomad.smartClient4s.cache.redis

import cats.effect.IO
import com.github.gekomad.smartClient4s.cache.CacheTrait
import com.github.gekomad.smartClient4s.model.{FEcontext, PropertiesSmartClient4s, RedisConf}
import io.circe.{Decoder, Encoder, Printer}
import io.circe.parser.decode
import io.lettuce.core.{ClientOptions, RedisClient, RedisURI, ScanArgs, ScanCursor, SetArgs, SocketOptions, SslVerifyMode}
import io.lettuce.core.api.sync.RedisCommands
import io.lettuce.core.codec.StringCodec
import scala.jdk.DurationConverters.*
import java.nio.charset.StandardCharsets.UTF_8
import java.util.Base64
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import scala.util.Using

private[smartClient4s] final class RedisCache[K: Encoder, V: Encoder: Decoder](
  override val cacheName: Option[String],
  conf: RedisConf
) extends CacheTrait[K, V] { 
  require(
    conf.redisUri.scheme.exists(scheme => Set("redis", "rediss").contains(scheme.value.toString)) &&
      conf.redisUri.host.isDefined && conf.redisUri.port.exists(port => port > 0 && port <= 65535),
    "Expected a redis:// or rediss:// URI with a host and port"
  )
  require(conf.expireAfterWrite.forall(_ >= Duration.Zero), "expireAfterWrite must be non-negative")

  private val keyPrinter = Printer.noSpaces.copy(sortKeys = true)
  private val prefix = {
    val encodedName = Encoder[Option[String]].apply(cacheName).noSpaces.getBytes(UTF_8)
    s"smart-client4s:v1:${Base64.getUrlEncoder.withoutPadding().encodeToString(encodedName)}:"
  }
  private val redisUri = {
    val uri = RedisURI.create(conf.redisUri.renderString)
    uri.setTimeout(RedisCache.timeout)
    uri.setVerifyPeer(SslVerifyMode.FULL)
    uri
  }

  private def redisKey(key: K): String = prefix + keyPrinter.print(Encoder[K].apply(key))

  private def withRedis[A](operation: RedisCommands[String, String] => A): IO[A] =
    IO.blocking(Using.resource(RedisCache.client.connect(StringCodec.UTF8, redisUri))(connection => operation(connection.sync())))

  private def read(commands: RedisCommands[String, String], key: String): Option[V] =
    Option(commands.get(key)).map(value => decode[V](value).fold(throw _, identity))

  private def setArgs(ttl: Option[FiniteDuration]): Option[SetArgs] =
    List(ttl, conf.expireAfterWrite).flatten.minOption match {
      case Some(duration) if duration <= Duration.Zero => None
      case Some(duration)                              => Some(SetArgs.Builder.px(math.max(1L, duration.toMillis)))
      case None                                        => Some(new SetArgs())
    }

  private def write(commands: RedisCommands[String, String], key: String, value: V, args: Option[SetArgs]): Unit =
    args match {
      case Some(options) =>
        val _ = commands.set(key, Encoder[V].apply(value).noSpaces, options)
      case None =>
        val _ = commands.del(key)
    }

  private def transact(commands: RedisCommands[String, String])(queue: => Unit): Boolean = {
    val _ = commands.multi()
    queue
    val result = commands.exec()
    result.asScala.foreach {
      case error: Throwable => throw error
      case _                => ()
    }
    !result.wasDiscarded()
  }

  override def get(key: K)(implicit feContext: Option[FEcontext]): IO[Option[V]] =
    withRedis(commands => read(commands, redisKey(key)))

  override def upSert(key: K, value: V)(implicit feContext: Option[FEcontext]): IO[Unit] = upSert(key, value, None)

  override def upSert(key: K, value: V, ttl: Option[FiniteDuration])(implicit feContext: Option[FEcontext]): IO[Unit] =
    withRedis(commands => write(commands, redisKey(key), value, setArgs(ttl.orElse(conf.defaultTTL))))

  override def upSert(map: Map[K, V], ttl: Option[FiniteDuration])(implicit
    feContext: Option[FEcontext],
    env: PropertiesSmartClient4s
  ): IO[Unit] =
    if (map.isEmpty) IO.unit
    else
      withRedis { commands =>
        val args = setArgs(ttl.orElse(env.cacheConf.flatMap(_.redisConf).flatMap(_.defaultTTL)))
        val _ = transact(commands) {
          map.foreach { (key, value) => write(commands, redisKey(key), value, args) }
        }
      }

  override def append[A](key: K, values: List[A], ttl: Option[FiniteDuration])(using ev: V <:< List[A])(implicit
    feContext: Option[FEcontext]
  ): IO[Unit] = {
    val attempt = withRedis { commands =>
      val entry   = redisKey(key)
      val _       = commands.watch(entry)
      val updated = read(commands, entry).fold(values)(current => (ev(current) ++ values).distinct)
      val args    = setArgs(ttl.orElse(conf.defaultTTL))
      transact(commands)(write(commands, entry, updated.asInstanceOf[V], args))
    }
    def retry(remaining: Int): IO[Unit] = attempt.flatMap {
      case true                   => IO.unit
      case false if remaining > 0 => retry(remaining - 1)
      case false                  => IO.raiseError(new IllegalStateException("Redis cache entry changed repeatedly during append"))
    }
    retry(8)
  }

  override def delete(key: K)(implicit feContext: Option[FEcontext]): IO[Unit] = delete(List(key))

  override def delete(keys: Iterable[K])(implicit feContext: Option[FEcontext]): IO[Unit] =
    if (keys.isEmpty) IO.unit
    else
      withRedis { commands =>
        val _ = commands.del(keys.iterator.map(redisKey).toSeq*)
      }

  private def scan(commands: RedisCommands[String, String])(visit: java.util.List[String] => Unit): Unit = {
    val args   = ScanArgs.Builder.matches(s"$prefix*")
    var cursor = ScanCursor.INITIAL
    while (!cursor.isFinished) {
      val page = commands.scan(cursor, args)
      visit(page.getKeys)
      cursor = page
    }
  }

  override def invalidate: IO[Unit] = withRedis { commands =>
    scan(commands) { keys =>
      if (!keys.isEmpty) {
        val _ = commands.unlink(keys.asScala.toSeq*)
      }
    }
  }

  override def clean: IO[Unit] = IO.unit // Redis expires entries on the server.

  override def estimatedSize: IO[Long] = withRedis { commands =>
    var size = 0L
    scan(commands)(keys => size += keys.size().toLong)
    size
  }
}

private object RedisCache { 
  val timeout = 2.seconds.toJava //TODO

  lazy val client: RedisClient = {
    val client = RedisClient.create()
    client.setOptions(
      ClientOptions
        .builder()
        .autoReconnect(false)
        .socketOptions(SocketOptions.builder().connectTimeout(timeout).build())
        .build()
    )
    Runtime.getRuntime.addShutdownHook(new Thread(() => client.shutdown(), "smart-client4s-redis-shutdown"))
    client
  }
}
