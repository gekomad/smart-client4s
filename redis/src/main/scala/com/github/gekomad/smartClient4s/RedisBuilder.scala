package com.github.gekomad.smartClient4s

import com.github.gekomad.smartClient4s.cache.CacheTrait
import com.github.gekomad.smartClient4s.cache.redis.RedisCache
import com.github.gekomad.smartClient4s.model.PropertiesSmartClient4s
import com.github.gekomad.smartClient4s.util.DecoderCirce.given
import io.circe.{Decoder, Encoder}
import org.http4s.Status

class RedisBuilder extends RedisCacheBuilder {
  def create[K: Encoder, V: Encoder: Decoder](name: Option[String] = None)(using
    propertiesSmartClient4s: PropertiesSmartClient4s
  ): Option[CacheTrait[K, V]] =
    propertiesSmartClient4s.cacheConf.flatMap(_.redisConf).map(conf => new RedisCache[K, V](name, conf))

  override def createHttpCache(name: Option[String])(implicit
    propertiesSmartClient4s: PropertiesSmartClient4s
  ): Option[CacheTrait[String, (String, Status)]] = create[String, (String, Status)](name)
}

object RedisBuilder extends RedisBuilder
