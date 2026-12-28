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
        docker volume create redis-data
        docker run -d --name redis-local \
        -p 127.0.0.1:6379:6379 \
        -v redis-data:/data \
        --restart unless-stopped \
        redis:alpine redis-server --appendonly yes


        sbt 'redis/test'
## Redis module

The `redis` sbt subproject packages `RedisBuilder` as `com.github.gekomad:smart-client4s-redis_3`.
It depends on `smart-client4s_3` at the same version. Add the Redis module, set `CacheConf`, and select `CacheType.RedisType` to cache HTTP responses in Redis.

```scala
import com.github.gekomad.smartClient4s.{CacheType, HttpClientProvider}
import com.github.gekomad.smartClient4s.model.{CacheConf, HttpClientConf, PropertiesSmartClient4s}
import java.net.URI
import scala.concurrent.duration.*

given PropertiesSmartClient4s = PropertiesSmartClient4s(
  httpClientConf = HttpClientConf(10.seconds),
  logConf = None,
  cacheConf = Some(CacheConf(
    maxSize = None,
    defaultTTL = Some(5.minutes),
    clearScheduler = None,
    expireAfterWrite = None,
    expireAfterAccess = None,
    redisUri = URI.create("redis://localhost:6379/0")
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
  
[See the documentation](https://gekomad.github.io/smart-client4s/)
