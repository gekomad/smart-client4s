package com.github.gekomad.smartClient4s

import com.github.gekomad.smartClient4s.cache.CacheTrait
import com.github.gekomad.smartClient4s.model.PropertiesSmartClient4s
import org.http4s.Status

private[smartClient4s] trait CacheBuilder {
  def create[K, V](name: Option[String] = None)(implicit propertiesSmartClient4s: PropertiesSmartClient4s): Option[CacheTrait[K, V]]
}

private[smartClient4s] trait RedisCacheBuilder {
  def createHttpCache(name: Option[String])(implicit
    propertiesSmartClient4s: PropertiesSmartClient4s
  ): Option[CacheTrait[String, (String, Status)]]
}

private[smartClient4s] trait MemcachedCacheBuilder {
  def createHttpCache(name: Option[String])(implicit
    propertiesSmartClient4s: PropertiesSmartClient4s
  ): Option[CacheTrait[String, (String, Status)]]
}
