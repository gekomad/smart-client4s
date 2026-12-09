SmartClient4s
=========
Http4s client with proxy, cache and log
---
    Need JDK 11+

## Add the library to your project

The latest version of the library is available for Scala 3.

`libraryDependencies += "com.github.gekomad" %% "smart-client4s" % "0.3.1"`


```scala
import io.circe.Json
import org.http4s.Method.GET
import org.http4s.Uri
import com.github.gekomad.smartClient4s.model.{BasicToken, CacheConf, HttpClientConf, PropertiesSmartClient4s, UriAndOpt}
import scala.concurrent.duration.*
import com.github.gekomad.smartClient4s.util.Retry

given Retry = Retry(1, 1.second)
given PropertiesSmartClient4s = PropertiesSmartClient4s(
  httpClientConf = HttpClientConf(timeout = 20.seconds),
  logConf = None,
  cacheConf = Some(CacheConf(defaultTTL = 2.hour, maxSize = Some(3000)))
)
val body: Json = ???
val uri: Uri   = ???
val basicToken = BasicToken.apply("user", "pass")
for {
  client <- HttpClientProvider.httpClientsResource(proxy = None)
  (payload, status, fromCache) <- client.call[Json /* input type */, String /* output output*/ ](
    UriAndOpt(uri = uri, basicToken = Some(basicToken)),
    body = Some(body),
    method = GET,
    timeout = 10.second,
    ttlCache = Some(1.hour)
  )
} yield {
  assert(status.isSuccess)
  assert(payload == "Hello")
  assert(fromCache == true)
}
```


Stream

```scala

import fs2.text
import cats.effect.IO
import com.github.gekomad.smartClient4s.model.{BasicToken, HttpClientConf, PropertiesSmartClient4s, UriAndOpt}
import scala.concurrent.duration.*
import org.http4s.Method.GET
import org.http4s.implicits.uri
import com.github.gekomad.smartClient4s.model.FEcontext

given Option[FEcontext] = None
given PropertiesSmartClient4s = PropertiesSmartClient4s(
  httpClientConf = HttpClientConf(timeout = 20.seconds),
  logConf = None,
  cacheConf = None
)
val timeout = 1.seconds

for {
  client <- HttpClientProvider.httpClientsResource(proxy = None)
  (time, (status, value)) <- client
    .resource(
      UriAndOpt(uri"http://127.0.0.1:9111/api/csv", basicToken = Some(BasicToken.apply("admin", "pass123"))),
      GET
    )
    .use { response =>
      response.body
        .through(text.utf8.decode)
        .through(text.lines)
        .filter(line => line.startsWith("foo"))
        .compile
        .toList
        .map(records => (response.status, records))
    }
    .timeout(timeout)
    .timed
} yield {
  assert(status.code == 200)
  println(s"time: $time")
  println(value)
}

```