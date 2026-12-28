val http4sVersion = "1.0.0-M50"
val circeVersion  = "0.14.17"

ThisBuild / version      := "0.3.3-SNAPSHOT"
ThisBuild / scalaVersion := "3.9.0"

lazy val root = project
  .in(file("."))
  .settings(
    name              := "smart-client4s",
    semanticdbEnabled := true,
    semanticdbVersion := scalafixSemanticdb.revision,
    scalafmtOnCompile := true,
    libraryDependencies ++= Seq(
      "org.http4s"                   %% "http4s-circe"          % http4sVersion,
      "org.http4s"                   %% "http4s-dsl"            % http4sVersion,
      "org.http4s"                   %% "http4s-client"         % http4sVersion,
      "io.circe"                     %% "circe-generic"         % circeVersion,
      "io.circe"                     %% "circe-parser"          % circeVersion,
      "com.github.cb372"             %% "cats-retry"            % "4.0.0",
      "org.typelevel"                %% "log4cats-slf4j"        % "2.8.0",
      "com.github.ben-manes.caffeine" % "caffeine"              % "3.3.1",
      "ch.qos.logback"                % "logback-classic"       % "1.6.10",
      "org.http4s"                   %% "http4s-ember-server"   % http4sVersion % Test,
      "org.typelevel"                %% "munit-cats-effect"     % "2.2.1"       % Test,
      "org.http4s"                   %% "http4s-client-testkit" % http4sVersion % Test
    )
  )

lazy val redis = project
  .in(file("redis"))
  .dependsOn(root)
  .settings(
    name        := "smart-client4s-redis",
    description := "Redis cache builder for SmartClient4s",
    libraryDependencies ++= Seq(
      "io.lettuce"    % "lettuce-core"      % "7.9.0.RELEASE",
      "org.typelevel" %% "munit-cats-effect" % "2.2.1" % Test
    )
  )

lazy val memcached = project
  .in(file("memcached"))
  .dependsOn(root)
  .settings(
    name        := "smart-client4s-memcached",
    description := "Memcached cache builder for SmartClient4s",
    libraryDependencies += "org.typelevel" %% "munit-cats-effect" % "2.2.1" % Test
  )

ThisBuild / scalacOptions ++= Seq(
  "-Xmax-inlines",
  "300",
  "-language:postfixOps",
  "-deprecation",
  "-feature",
  "-unchecked",
  "-old-syntax",
  "-rewrite",
  "-source",
  "3.7-migration",
  "-rewrite",
  "-Werror",
  "-Wvalue-discard",
  "-Wunused:all",
  "-Wnonunit-statement"
)

testFrameworks += new TestFramework("munit.Framework")
Test / parallelExecution := false
