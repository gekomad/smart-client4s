SmartClient4s
=========

Make HTTP requests from Scala 3 with SmartClient4s. Choose how to connect and whether to reuse responses (cache). With logging enabled, you can review recorded HTTP calls and their request and response bodies in an HTML [dashboard](https://gekomad.github.io/http-scope/index.html).

## Add the library to your project

The latest version of the library is available for Scala 3.

`libraryDependencies += "com.github.gekomad" %% "smart-client4s" % "0.3.2"`

## Test

    sbt test

## Test Redis module
        docker rm -f redis-local 2>/dev/null
        docker volume rm redis-data
        docker volume create redis-data
        docker run -d --name redis-local \
        -p 127.0.0.1:6379:6379 \
        -v redis-data:/data \
        --restart unless-stopped \
        redis:alpine redis-server --appendonly yes


        sbt 'redis/test'

## Test Memcached module
    docker rm -f memcached 2>/dev/null
    docker run -d --name memcached \
    -p 11211:11211 \
    memcached

    sbt 'memcached/test'

## Redis module

The `redis` sbt subproject packages `RedisBuilder` as `com.github.gekomad:smart-client4s-redis_3`.
It depends on `smart-client4s_3` at the same version. Add the Redis module, set `CacheConf`, and select `CacheType.RedisType` to cache HTTP responses in Redis.

```scala
import com.github.gekomad.smartClient4s.{CacheType, HttpClientProvider}
import com.github.gekomad.smartClient4s.model.{CacheConf, HttpClientConf, PropertiesSmartClient4s, RedisConf}
import org.http4s.Uri
import scala.concurrent.duration.*

given PropertiesSmartClient4s = PropertiesSmartClient4s(
  httpClientConf = HttpClientConf(10.seconds),
  logConf = None,
  cacheConf = Some(CacheConf(
    caffeineConf = None,
    redisConf = Some(RedisConf(
      defaultTTL = Some(5.minutes),
      expireAfterWrite = None,
      redisUri = Some(Uri.unsafeFromString("redis://localhost:6379/0"))
    ))
  ))
)

val client = HttpClientProvider.httpClientsResource(
  proxy = None,
  name = Some("orders"),
  cacheType = CacheType.RedisType
)
```

Pass `ttlCache = Some(...)` on HTTP calls you want to cache. Redis applies that TTL, capped by `expireAfterWrite` when configured. Direct `RedisBuilder` writes use `defaultTTL` when no per-write TTL is provided. `maxSize`, `clearScheduler`, and `expireAfterAccess` are Caffeine settings.

Clients connected to the same Redis database with the same `name` share cache entries. Assign a distinct name to each application cache in a shared database. The URI defaults to `redis://localhost:6379` and supports credentials, a database number, and `rediss://` for TLS. Redis errors propagate to the caller.

## Memcached module

Add `com.github.gekomad` %% `smart-client4s-memcached` at the same version as `smart-client4s`. Set `memcachedConf` and select `CacheType.MemcachedType`. The URI defaults to `memcached://localhost:11211`. The module uses a single Memcached 1.6 server with the Meta protocol and CAS enabled.

```scala
import com.github.gekomad.smartClient4s.{CacheType, HttpClientProvider}
import com.github.gekomad.smartClient4s.model.{CacheConf, HttpClientConf, MemcachedConf, PropertiesSmartClient4s}
import org.http4s.Uri
import scala.concurrent.duration.*

given PropertiesSmartClient4s = PropertiesSmartClient4s(
  httpClientConf = HttpClientConf(10.seconds),
  logConf = None,
  cacheConf = Some(CacheConf(
    caffeineConf = None,
    redisConf = None,
    memcachedConf = Some(MemcachedConf(
      maxSize = None,
      defaultTTL = Some(5.minutes),
      clearScheduler = None,
      expireAfterWrite = None,
      memcachedUri = Some(Uri.unsafeFromString("memcached://localhost:11211"))
    ))
  ))
)

val client = HttpClientProvider.httpClientsResource(None, Some("orders"), CacheType.MemcachedType)
```

Clients connected to the same server with the same cache name share entries. Invalidating a cache rotates its namespace. Memcached reclaims the previous entries as they expire or are evicted. `estimatedSize` tracks inserts and explicit deletes in the active namespace and can overcount entries the server has expired or evicted. Batch writes apply entries individually.

Memcached rounds positive TTLs up to whole seconds. `expireAfterWrite` caps the per-write TTL or `defaultTTL`. A `LocalTime` in `clearScheduler` also caps entries at the next occurrence of that time in the JVM's time zone. Memcached handles expiry when `clearScheduler` is unset or set to `CaffeineScheduler.ClearScheduler`. With `maxSize` set, entries occupy a fixed number of slots and a colliding write replaces the previous entry in that slot.

Run the integration suite against a local Memcached server with `sbt 'memcached/test'`. Set `MEMCACHED_URI` to test against a different endpoint.

[See the documentation](https://gekomad.github.io/smart-client4s/)
