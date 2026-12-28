SmartClient4s
=========

Make HTTP requests from Scala 3 with SmartClient4s. Choose how to connect and whether to reuse responses (cache). With logging enabled, you can review recorded HTTP calls and their request and response bodies in an HTML [dashboard](https://gekomad.github.io/http-scope/index.html).

## Add the library to your project

The latest version of the library is available for Scala 3.

`libraryDependencies += "com.github.gekomad" %% "smart-client4s" % "0.3.2"`

**Optionally** you can use Redis 

`libraryDependencies += "com.github.gekomad" %% "smart-client4s-redis" % "0.3.2"`

or Memcached

`libraryDependencies += "com.github.gekomad" %% "smart-client4s-memcached" % "0.3.2"`

[See the documentation](https://gekomad.github.io/smart-client4s/)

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

