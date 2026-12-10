package com.github.gekomad.smartClient4s

import cats.effect.IO
import com.github.gekomad.smartClient4s.cache.caffeine.CatsCaffeine
import com.github.gekomad.smartClient4s.model.PropertiesSmartClient4s
import com.github.gekomad.smartClient4s.util.TestUtil.PropertiesSmartClient4sIT
import com.github.gekomad.smartClient4s.model.FEcontext
import munit.CatsEffectSuite
import scala.concurrent.duration.DurationInt

class CaffeineTest extends CatsEffectSuite {
  private given Option[FEcontext]       = None
  private given PropertiesSmartClient4s = PropertiesSmartClient4sIT

  test("CatsCaffeine invalidate") {
    CatsCaffeine[Int, String](
      maximumSize = None,
      defaultTTL = Some(1.hour),
      clearScheduler = None,
      expireAfterWrite = None,
      expireAfterAccess = None
    ).map { cache =>
      for {
        _ <- cache.upSert(1, "foo")
        a <- cache.get(1)
        _ = assert(a.contains("foo"))
        _ <- cache.invalidate
        a <- cache.get(1)
      } yield assert(a.isEmpty)
    }.sequence
  }
  test("CatsCaffeine delete") {
    CatsCaffeine[Int, String](
      maximumSize = None,
      defaultTTL = Some(1.hour),
      clearScheduler = None,
      expireAfterWrite = None,
      expireAfterAccess = None
    ).map { cache =>
      for {
        _ <- cache.upSert(1, "foo")
        a <- cache.get(1)
        _ = assert(a.contains("foo"))
        _ <- cache.delete(1)
        a <- cache.get(1)
      } yield assert(a.isEmpty)
    }.sequence
  }

  test("CatsCaffeine test1") {
    CatsCaffeine[Int, String](
      maximumSize = None,
      defaultTTL = Some(400.millis),
      clearScheduler = None,
      expireAfterWrite = None,
      expireAfterAccess = None
    ).map { cache =>
      for {
        _ <- cache.upSert(1, "baz")
        _ <- cache.upSert(1, "foo", Some(5.seconds))
        a <- cache.get(1)
        _ = assert(a.contains("foo"))
        _ <- IO.sleep(1.seconds)
        b <- cache.get(1)
      } yield assert(b.contains("foo"))
    }.sequence
  }

  test("CatsCaffeine test") {
    CatsCaffeine[Int, String](
      maximumSize = None,
      defaultTTL = Some(400.millis),
      clearScheduler = None,
      expireAfterWrite = None,
      expireAfterAccess = None
    ).map { cache =>
      for {
        _ <- cache.upSert(1, "baz")
        _ <- cache.upSert(1, "foo")
        a <- cache.get(1)
        _ = assert(a.contains("foo"))
        _ <- IO.sleep(1.seconds)
        b <- cache.get(1)
      } yield assert(b.isEmpty)
    }.sequence
  }

  test("expireAfterWrite test") {
    CatsCaffeine[Int, String](
      maximumSize = None,
      defaultTTL = None,
      clearScheduler = None,
      expireAfterWrite = Some(50.millis),
      expireAfterAccess = None
    ).map { cache =>
      for {
        _ <- cache.upSert(1, "foo")
        a <- cache.get(1)
        _ = assert(a.contains("foo"))
        _ <- IO.sleep(1.seconds)
        b <- cache.get(1)
      } yield assert(b.isEmpty)
    }.sequence
  }
  test("expireAfterAccess test") {
    CatsCaffeine[Int, String](
      maximumSize = None,
      defaultTTL = None,
      clearScheduler = None,
      expireAfterWrite = None,
      expireAfterAccess = Some(50.millis)
    ).map { cache =>
      for {
        _ <- cache.upSert(1, "foo")
        a <- cache.get(1)
        _ = assert(a.contains("foo"))
        _ <- IO.sleep(1.seconds)
        b <- cache.get(1)
      } yield assert(b.isEmpty)
    }.sequence
  }

  test("reads renew the idle timeout within the TTL and write limits") {
    CatsCaffeine[Int, String](
      defaultTTL = None,
      expireAfterWrite = Some(1500.millis),
      expireAfterAccess = Some(600.millis)
    ).map { cache =>
      for {
        _              <- cache.upSert(1, "ttl", Some(1.second))
        _              <- cache.upSert(2, "write limit")
        _              <- IO.sleep(350.millis)
        _              <- cache.get(1)
        _              <- cache.get(2)
        _              <- IO.sleep(350.millis)
        withTTL        <- cache.get(1)
        withWriteLimit <- cache.get(2)
        _ = assert(withTTL.contains("ttl"))
        _ = assert(withWriteLimit.contains("write limit"))
        _                <- IO.sleep(350.millis)
        afterTTL         <- cache.get(1)
        beforeWriteLimit <- cache.get(2)
        _ = assert(afterTTL.isEmpty)
        _ = assert(beforeWriteLimit.contains("write limit"))
        _               <- IO.sleep(500.millis)
        afterWriteLimit <- cache.get(2)
      } yield assert(afterWriteLimit.isEmpty)
    }.sequence
  }

  test("CatsCaffeine test Map") {
    CatsCaffeine[Int, String]().map { cache =>
      for {
        _ <- cache.upSert(Map(1 -> "baz", 2 -> "foo"))
        a <- cache.get(1)
        _ = assert(a.contains("baz"))
        a <- cache.get(2)
        _ = assert(a.contains("foo"))
        _    <- cache.delete(List(1, 2)) // Iterable type
        size <- cache.estimatedSize
      } yield assert(size == 0)
    }.sequence
  }

  test("CatsCaffeine test max size") {
    CatsCaffeine[Int, String](maximumSize = Some(1)).map { cache =>
      for {
        _  <- cache.upSert(1, "foo")
        s1 <- cache.estimatedSize
        _ = assert(s1 == 1)
        _  <- cache.upSert(2, "bar")
        _  <- IO.sleep(1.seconds)
        s2 <- cache.estimatedSize
      } yield assert(s2 == 1)
    }.sequence
  }

}
