package com.github.gekomad.smartClient4s

import cats.effect.{IO, Resource}
import cats.syntax.all.*
import com.github.gekomad.smartClient4s.model.{CacheConf, FEcontext, HttpClientConf, MemcachedConf, PropertiesSmartClient4s, UriAndOpt}
import com.github.gekomad.smartClient4s.util.{CallCodec, Retry}
import com.sun.net.httpserver.HttpServer
import munit.CatsEffectSuite
import org.http4s.{Method, Status, Uri}
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets.UTF_8
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import scala.concurrent.duration.*

class MemcachedCacheTest extends CatsEffectSuite {
  private given Option[FEcontext] = None
  private given Retry             = Retry(0, Duration.Zero)
  import CallCodec.given

  private val config = MemcachedConf(
    maxSize = None,
    defaultTTL = None,
    clearScheduler = None,
    expireAfterWrite = None,
    memcachedUri = Uri.unsafeFromString("memcached://localhost:11211")
  )

  private def properties(conf: MemcachedConf): PropertiesSmartClient4s =
    PropertiesSmartClient4s(HttpClientConf(5.seconds), None, Some(CacheConf(None, None, Some(conf))))

  private def cacheName: Option[String] = Some(UUID.randomUUID().toString)

  private def httpServer(requests: AtomicInteger): Resource[IO, HttpServer] =
    Resource
      .make(IO.blocking(HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0)))(server => IO.blocking(server.stop(0)))
      .evalTap { server =>
        IO.blocking {
          val _ = server.createContext(
            "/",
            exchange => {
              val payload = s"Response ${requests.incrementAndGet()}".getBytes(UTF_8)
              exchange.sendResponseHeaders(201, payload.length.toLong)
              try exchange.getResponseBody.write(payload)
              finally exchange.close()
            }
          )
          server.start()
        }
      }

  test("MemcachedType discovers the provider and shares HTTP responses and invalidation") {
    given PropertiesSmartClient4s = properties(config)
    val name                      = cacheName
    val requests                  = new AtomicInteger()
    httpServer(requests).use { server =>
      val uri = UriAndOpt(Uri.unsafeFromString(s"http://127.0.0.1:${server.getAddress.getPort}/"))
      for {
        first  <- HttpClientProvider.httpClientsResource(None, name, CacheType.MemcachedType)
        second <- HttpClientProvider.httpClientsResource(None, name, CacheType.MemcachedType)
        _ <- (for {
          initial <- first.callWithInfo[Unit, String](uri, Method.GET, ttlCache = Some(30.seconds))
          hit     <- second.callWithInfo[Unit, String](uri, Method.GET, ttlCache = Some(30.seconds))
          _ = assertEquals((initial._1, initial._2, initial._3), ("Response 1", Status.Created, false))
          _ = assertEquals((hit._1, hit._2, hit._3), ("Response 1", Status.Created, true))
          _         <- second.invalidateCache
          refreshed <- first.callWithInfo[Unit, String](uri, Method.GET, ttlCache = Some(30.seconds))
        } yield assertEquals((refreshed._1, refreshed._2, refreshed._3), ("Response 2", Status.Created, false)))
          .guarantee(first.invalidateCache.void)
      } yield ()
    }
  }

  test("writes and concurrent appends use one namespace and invalidation preserves other namespaces") {
    given PropertiesSmartClient4s = properties(config.copy(defaultTTL = Some(30.seconds)))
    val name                      = cacheName
    val cache                     = MemcachedBuilder.create[String, List[String]](name).get
    val shared                    = MemcachedBuilder.create[String, List[String]](name).get
    val other                     = MemcachedBuilder.create[String, List[String]](cacheName).get
    val key                       = "\u00e8\n" * 200
    (for {
      _ <- cache.upSert(Map(key -> List("initial"), "extra" -> List("a")))
      _ <- other.upSert(key, List("other"))
      values = List("à", "b\r\nc", "d")
      _        <- values.parTraverse_(value => shared.append(key, List(value)))
      appended <- cache.get(key)
      _ = assertEquals(appended.map(_.toSet), Some(values.toSet + "initial"))
      size <- shared.estimatedSize
      _ = assertEquals(size, 2L)
      _           <- shared.delete(List("extra", "missing"))
      afterDelete <- cache.estimatedSize
      _ = assertEquals(afterDelete, 1L)
      _         <- cache.invalidate
      removed   <- shared.get(key)
      untouched <- other.get(key)
    } yield {
      assertEquals(removed, None)
      assertEquals(untouched, Some(List("other")))
    }).guarantee(cache.invalidate *> other.invalidate)
  }

  test("TTL and write cap expire entries, and deleting a colliding key preserves the stored entry") {
    given PropertiesSmartClient4s = properties(config.copy(maxSize = Some(1L), defaultTTL = Some(1.second), expireAfterWrite = Some(2.seconds)))
    val cache                     = MemcachedBuilder.create[String, String](cacheName).get
    (for {
      _       <- cache.upSert("default", "value")
      _       <- IO.sleep(1250.millis)
      expired <- cache.get("default")
      _ = assertEquals(expired, None)
      _      <- cache.upSert("capped", "value", Some(10.seconds))
      _      <- cache.delete("default")
      stored <- cache.get("capped")
      _ = assertEquals(stored, Some("value"))
      _      <- IO.sleep(2250.millis)
      capped <- cache.get("capped")
    } yield assertEquals(capped, None)).guarantee(cache.invalidate)
  }
}
