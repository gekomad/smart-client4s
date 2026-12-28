package com.github.gekomad.smartClient4s.util

import com.github.gekomad.smartClient4s.model.{CacheConf, CaffeineConf, HttpClientConf, PropertiesSmartClient4s}

import scala.concurrent.duration.DurationInt

object TestUtil {

  case class TestMyData(name: String, age: Int)

  val PropertiesSmartClient4sIT = PropertiesSmartClient4s(
    httpClientConf = HttpClientConf(timeout = 20.seconds),
    logConf = None,
    cacheConf = Some(
      CacheConf(
        caffeineConf = Some(
          CaffeineConf(
            defaultTTL = Some(2.hour),
            maxSize = Some(3000),
            clearScheduler = None,
            expireAfterWrite = None,
            expireAfterAccess = None
          )
        ),
        redisConf = None
      )
    )
  )

}
