package com.github.gekomad.smartClient4s.cache.caffeine

import com.github.benmanes.caffeine.cache.{Cache, Caffeine, Expiry, Scheduler}

import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import cats.effect.IO
import com.github.gekomad.smartClient4s.cache.caffeine.CaffeineScheduler.ClearScheduler
import com.github.gekomad.smartClient4s.cache.{CacheTrait, ElementWithTTL}
import com.github.gekomad.smartClient4s.model.PropertiesSmartClient4s
import com.github.gekomad.smartClient4s.util.{Plogger, PloggerIO}
import com.github.gekomad.smartClient4s.model.FEcontext

import java.time.{LocalTime, ZonedDateTime}
import java.util.concurrent.TimeUnit

enum CaffeineScheduler {
  case ClearScheduler
}

private class CatsCaffeine[@specialized(Int, Long) K, @specialized(Int, Long) V](
  name: Option[String],
  val defaultTTL: Option[FiniteDuration],
  private val cache: Cache[K, ElementWithTTL[V]]
) extends CacheTrait[K, V] {
  private implicit val logger: PloggerIO = PloggerIO(this.getClass)
  override val cacheName: Option[String] = name
  override def append[A](key: K, values: List[A], ttl: Option[FiniteDuration] = None)(using
    ev: V <:< List[A]
  )(implicit feContext: Option[FEcontext]): IO[Unit] =
    for {
      current <- get(key)
      _ <- current match {
        case Some(value) => upSert(key, (value ++ values).distinct.asInstanceOf[V], ttl)
        case None        => upSert(key, values.asInstanceOf[V], ttl)
      }
    } yield ()

  override def get(key: K)(implicit feContext: Option[FEcontext]): IO[Option[V]] = {
    val a =
      IO(Option(cache.getIfPresent(key))).flatTap { opt =>
        logger.debug(s"$name get $key found from cache: ${opt.isDefined}")
      }
    a.map { _.fold(None: Option[V])(a => Some(a.value)) }
  }

  def upSert(key: K, value: V)(implicit feContext: Option[FEcontext]): IO[Unit] = upSert(key, value, None)
  def upSert(key: K, value: V, ttl: Option[FiniteDuration])(implicit feContext: Option[FEcontext]): IO[Unit] =
    logger.debug(s"$name upSert $key") *> IO(
      cache.put(key, ElementWithTTL(value, ttl.orElse(defaultTTL)))
    )

  def upSert(map: Map[K, V], ttl: Option[FiniteDuration] = None)(implicit feContext: Option[FEcontext], env: PropertiesSmartClient4s): IO[Unit] =
    if (map.isEmpty) IO.unit
    else
      logger.debug(s"$name upSert batch size=${map.size}") *> IO {
        val effectiveTTL = ttl.orElse(env.cacheConf.flatMap(_.caffeineConf).flatMap(_.defaultTTL))
        val entries = map.map { (key, value) =>
          key -> ElementWithTTL(value, effectiveTTL)
        }
        cache.putAll(entries.asJava)
      }
  def delete(key: K)(implicit feContext: Option[FEcontext]): IO[Unit] = logger.debug(s"$name delete $key") *> IO(cache.invalidate(key))
  def delete(keys: Iterable[K])(implicit feContext: Option[FEcontext]): IO[Unit] =
    if (keys.isEmpty) IO(()) else logger.debug(s"$name delete batch size=${keys.size}") *> IO(cache.invalidateAll(keys.asJava))
  def invalidate: IO[Unit]    = logger.debug(s"$name invalidate")(using None) *> IO(cache.invalidateAll())
  def clean: IO[Unit]         = logger.debug(s"$name clean")(using None) *> IO(cache.cleanUp())
  def estimatedSize: IO[Long] = IO(cache.estimatedSize())

}

object CatsCaffeine {
  private implicit val log: Plogger = Plogger(this.getClass)
  given Option[FEcontext]           = None
  import scala.util.chaining.*
  def apply[K, V](using env: PropertiesSmartClient4s)(
    cacheName: Option[String] = None,
    defaultTTL: Option[FiniteDuration] = env.cacheConf.flatMap(_.caffeineConf).flatMap(_.defaultTTL),
    maximumSize: Option[Long] = env.cacheConf.flatMap(_.caffeineConf).flatMap(_.maxSize),
    clearScheduler: Option[CaffeineScheduler | LocalTime] = env.cacheConf.flatMap(_.caffeineConf).flatMap(_.clearScheduler),
    expireAfterWrite: Option[FiniteDuration] = env.cacheConf.flatMap(_.caffeineConf).flatMap(_.expireAfterWrite),
    expireAfterAccess: Option[FiniteDuration] = env.cacheConf.flatMap(_.caffeineConf).flatMap(_.expireAfterAccess)
  ): Option[CacheTrait[K, V]] = env.cacheConf.flatMap(_.caffeineConf).map { _ =>

    val writeLimitNanos = expireAfterWrite.fold(Long.MaxValue) { duration =>
      require(duration.length >= 0L, "expireAfterWrite must be non-negative")
      duration.toNanos
    }
    val accessLimitNanos = expireAfterAccess.map { duration =>
      require(duration.length >= 0L, "expireAfterAccess must be non-negative")
      duration.toNanos
    }

    val expiryPolicy = new Expiry[K, ElementWithTTL[V]] {

      private def remainingWriteLifetime(item: ElementWithTTL[V], currentTime: Long): Long = {
        val lifetime = item.ttl.fold(writeLimitNanos)(ttl => math.min(ttl.toNanos, writeLimitNanos))
        val elapsed  = math.max(0L, currentTime - item.writtenAtNanos)
        math.max(0L, math.max(0L, lifetime) - elapsed)
      }

      override def expireAfterCreate(key: K, item: ElementWithTTL[V], currentTime: Long): Long =
        math.min(accessLimitNanos.getOrElse(Long.MaxValue), remainingWriteLifetime(item, currentTime))

      override def expireAfterUpdate(
        key: K,
        item: ElementWithTTL[V],
        currentTime: Long,
        currentDuration: Long
      ): Long = expireAfterCreate(key, item, currentTime)

      override def expireAfterRead(
        key: K,
        item: ElementWithTTL[V],
        currentTime: Long,
        currentDuration: Long
      ): Long = accessLimitNanos.fold(currentDuration) { limit =>
        math.min(limit, remainingWriteLifetime(item, currentTime))
      }
    }

    val ref1 =
      Caffeine
        .newBuilder()
        .tap(b => maximumSize.foreach(b.maximumSize))
        .expireAfter(expiryPolicy)

    val ref2 = clearScheduler match {
      case Some(value) =>
        value match {
          case ClearScheduler  => ref1.scheduler(Scheduler.systemScheduler())
          case time: LocalTime => ref1.scheduler(clearSchedulerAt(time))
        }
      case None => ref1
    }

    val ref: Cache[K, ElementWithTTL[V]] = ref2.build()
    new CatsCaffeine[K, V](name = cacheName, defaultTTL = defaultTTL, cache = ref)
  }

  private def clearSchedulerAt(time: LocalTime): Scheduler = {
    log.debug("start clearSchedulerAt")
    val systemScheduler = Scheduler.systemScheduler()
    (executor, command, delay, unit) => {
      val now       = ZonedDateTime.now()
      val deadline  = now.plusNanos(unit.toNanos(delay))
      val scheduled = deadline.toLocalDate.atTime(time).atZone(now.getZone)
      val nextRun =
        if (scheduled.isBefore(deadline)) deadline.toLocalDate.plusDays(1).atTime(time).atZone(now.getZone)
        else scheduled
      val wait = java.time.Duration.between(now, nextRun)
      systemScheduler.schedule(executor, command, TimeUnit.NANOSECONDS.convert(wait), TimeUnit.NANOSECONDS)
    }
  }
}
