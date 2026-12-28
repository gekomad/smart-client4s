package com.github.gekomad.smartClient4s

import cats.effect.*
import com.github.gekomad.smartClient4s.cache.CacheTrait
import com.github.gekomad.smartClient4s.model.*
import org.http4s.*
import org.http4s.client.Client
import org.http4s.jdkhttpclient.JdkHttpClient
import java.net.http.HttpClient
import java.net.{InetSocketAddress, ProxySelector}
import java.util.ServiceLoader

enum CacheType {
  case CaffeineType, RedisType, MemcachedType
}

object CaffeineBuilder extends CacheBuilder {
  import com.github.gekomad.smartClient4s.cache.caffeine.CatsCaffeine
  override def create[K, V](name: Option[String] = None)(implicit propertiesSmartClient4s: PropertiesSmartClient4s): Option[CacheTrait[K, V]] =
    CatsCaffeine[K, V](cacheName = name)
}

private def getCache(cacheType: CacheType, name: Option[String])(implicit
  propertiesSmartClient4s: PropertiesSmartClient4s
): Option[CacheTrait[String, (String, Status)]] =
  cacheType match {
    case CacheType.CaffeineType => CaffeineBuilder.create[String, (String, Status)]()
    case CacheType.RedisType =>
      val builder = ServiceLoader
        .load(classOf[RedisCacheBuilder])
        .findFirst()
        .orElseThrow(() => new IllegalStateException("RedisType requires the smart-client4s-redis dependency"))
      builder.createHttpCache(name)
    case CacheType.MemcachedType =>
      val builder = ServiceLoader
        .load(classOf[MemcachedCacheBuilder])
        .findFirst()
        .orElseThrow(() => new IllegalStateException("MemcachedType requires the smart-client4s-memcached dependency"))
      builder.createHttpCache(name)
  }

object HttpClientProvider {
  type HashKey = Option[String]

  def httpClientsResource(proxy: Option[ProxyUriPort], name: Option[String] = None, cacheType: CacheType)(implicit
    propertiesSmartClient4s: PropertiesSmartClient4s
  ): IO[Http4sClient] =
    httpClients(None).flatMap { httpClientLog =>
      httpClients(proxy).map { httpClient =>
        val logClient = Http4sClient(
          name = name.map(a => s"$a-logClient"),
          client = httpClientLog,
          logClient = None,
          cache = None
        )
        Http4sClient(
          name,
          httpClient,
          Some(logClient),
          cache = getCache(cacheType, name)
        )
      }
    }

  private def httpClients(useProxy: Option[ProxyUriPort])(implicit propertiesSmartClient4s: PropertiesSmartClient4s): IO[Client[IO]] = {
    import scala.jdk.DurationConverters.*
    val baseClient = HttpClient
      .newBuilder()
      .version(HttpClient.Version.HTTP_2)
      .connectTimeout(propertiesSmartClient4s.httpClientConf.handShakeTimeout.toJava)

    val cl = useProxy match {
      case Some(ProxyUriPort(host, port, proxyUser, proxyPass)) =>
        val c = baseClient.proxy(ProxySelector.of(new InetSocketAddress(host.toString, port.value)))
        proxyUser match {
          case Some(user) =>
            val pass = proxyPass.filter(_.nonEmpty).fold(Array.emptyCharArray)(_.toCharArray)
            c.authenticator(new java.net.Authenticator {
              override def getPasswordAuthentication: java.net.PasswordAuthentication =
                new java.net.PasswordAuthentication(user, pass)
            })
          case None => c
        }
      case None => baseClient
    }
    IO(JdkHttpClient[IO](cl.build()))
  }
}
