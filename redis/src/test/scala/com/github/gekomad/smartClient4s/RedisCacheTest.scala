package com.github.gekomad.smartClient4s

import cats.effect.{IO, Resource}
import cats.syntax.all.*
import com.github.gekomad.smartClient4s.model.{CacheConf, FEcontext, HttpClientConf, PropertiesSmartClient4s, RedisConf, UriAndOpt}
import com.github.gekomad.smartClient4s.util.{CallCodec, Retry}
import com.sun.net.httpserver.HttpServer
import munit.CatsEffectSuite
import org.http4s.{Method, Status, Uri}

import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets.UTF_8
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import scala.concurrent.duration.*

class RedisCacheTest extends CatsEffectSuite {
  private given Option[FEcontext] = None
  private given Retry = Retry(0, Duration.Zero)
  import CallCodec.given

  private def withRedis(run: CacheConf => IO[Unit]): IO[Unit] = IO.defer {
    val redis = RedisConf(
      defaultTTL = None,
      expireAfterWrite = None,
      redisUri = Uri.unsafeFromString("redis://127.0.0.1:6379/0")
    )
    run(CacheConf(caffeineConf = None, redisConf = Some(redis)))
  }

  private def httpServer(requests: AtomicInteger): Resource[IO, HttpServer] =
    Resource.make(IO.blocking(HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0)))(server => IO.blocking(server.stop(0)))
      .evalTap { server =>
        IO.blocking {
          val _ = server.createContext("/", exchange => {
            val payload = s"City ${requests.incrementAndGet()}".getBytes(UTF_8)
            exchange.sendResponseHeaders(201, payload.length.toLong)
            try exchange.getResponseBody.write(payload)
            finally exchange.close()
          })
          server.start()
        }
      }

  test("RedisType shares HTTP responses and invalidation between clients") {
    withRedis { conf =>
      given PropertiesSmartClient4s = PropertiesSmartClient4s(HttpClientConf(5.seconds), None, Some(conf))
      val requests = new AtomicInteger()
      val name = Some(UUID.randomUUID().toString)
      httpServer(requests).use { server =>
        val uri = UriAndOpt(Uri.unsafeFromString(s"http://127.0.0.1:${server.getAddress.getPort}/"))
        for {
          first <- HttpClientProvider.httpClientsResource(None, name, CacheType.RedisType)
          second <- HttpClientProvider.httpClientsResource(None, name, CacheType.RedisType)
          _ <- (for {
            response <- first.callWithInfo[Unit, String](uri, Method.GET, ttlCache = Some(30.seconds))
            cached <- second.callWithInfo[Unit, String](uri, Method.GET, ttlCache = Some(30.seconds))
            _ = assertEquals((response._1, response._2, response._3), ("City 1", Status.Created, false))
            _ = assertEquals((cached._1, cached._2, cached._3), ("City 1", Status.Created, true))
            _ <- first.invalidateCache
            refreshed <- second.callWithInfo[Unit, String](uri, Method.GET, ttlCache = Some(30.seconds))
          } yield assertEquals((refreshed._1, refreshed._2, refreshed._3), ("City 2", Status.Created, false)))
            .guarantee(first.invalidateCache.void)
        } yield ()
      }
    }
  }

  test("Redis isolates cache names and preserves concurrent appends") {
    withRedis { conf =>
      given PropertiesSmartClient4s = PropertiesSmartClient4s(HttpClientConf(5.seconds), None, Some(conf))
      val name = UUID.randomUUID().toString
      val cache = RedisBuilder.create[String, List[Int]](Some(s"$name*[a]")).get
      val other = RedisBuilder.create[String, List[Int]](Some(s"$name+a")).get
      (for {
        _ <- cache.upSert(Map("key" -> List(1), "extra" -> List(2)))
        _ <- other.upSert("key", List(7))
        _ <- List(2, 3, 4).parTraverse_(value => cache.append("key", List(value)))
        appended <- cache.get("key")
        _ = assertEquals(appended.map(_.sorted), Some(List(1, 2, 3, 4)))
        size <- cache.estimatedSize
        _ = assertEquals(size, 2L)
        _ <- cache.delete(List("extra", "missing"))
        deleted <- cache.get("extra")
        _ = assertEquals(deleted, None)
        _ <- cache.invalidate
        removed <- cache.get("key")
        untouched <- other.get("key")
      } yield {
        assertEquals(removed, None)
        assertEquals(untouched, Some(List(7)))
      }).guarantee(cache.invalidate *> other.invalidate)
    }
  }

  test("Redis expires entries using the default TTL and caps explicit TTL at expireAfterWrite") {
    withRedis { conf =>
      given PropertiesSmartClient4s = PropertiesSmartClient4s(
        HttpClientConf(5.seconds),
        None,
        Some(conf.copy(redisConf = conf.redisConf.map(_.copy(defaultTTL = Some(250.millis), expireAfterWrite = Some(1.second)))))
      )
      val cache = RedisBuilder.create[String, String](Some(UUID.randomUUID().toString)).get
      (for {
        _ <- cache.upSert("default", "value")
        _ <- cache.upSert("capped", "value", Some(10.seconds))
        _ <- cache.upSert("immediate", "value", Some(Duration.Zero))
        immediate <- cache.get("immediate")
        _ <- IO.sleep(1100.millis)
        defaultValue <- cache.get("default")
        capped <- cache.get("capped")
      } yield {
        assertEquals(immediate, None)
        assertEquals(defaultValue, None)
        assertEquals(capped, None)
      }).guarantee(cache.invalidate)
    }
  }
}
