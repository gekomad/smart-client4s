ThisBuild / organization         := "com.github.gekomad.smart-client4s"
ThisBuild / organizationName     := "com.github.gekomad"
ThisBuild / organizationHomepage := Some(url("https://github.com/gekomad"))

ThisBuild / scmInfo := Some(
  ScmInfo(
    url("https://github.com/gekomad/smart-client4s"),
    "scm:git@github.com:gekomad/smart-client4s.git"
  )
)

ThisBuild / developers := List(
  Developer(
    id = "gekomad",
    name = "Giuseppe Cannella",
    email = "giuseppe.cannella@gmail.com",
    url = url("https://github.com/gekomad")
  )
)

ThisBuild / description          := "Http4s client with proxy, cache and log"
ThisBuild / licenses             := List("Apache 2" -> new URL("http://www.apache.org/licenses/LICENSE-2.0.txt"))
ThisBuild / homepage             := Some(url("https://github.com/gekomad/smart-client4s"))
ThisBuild / pomIncludeRepository := { _ => false }
ThisBuild / publishMavenStyle    := true

credentials ++= {
  val centralCredentials = Path.userHome / ".sbt" / "sonatype_central_credentials"
  if (centralCredentials.isFile) Seq(Credentials(centralCredentials))
  else Nil
}

ThisBuild / publishTo := {
  val centralSnapshots = "https://central.sonatype.com/repository/maven-snapshots/"
  if (isSnapshot.value) Some("central-snapshots" at centralSnapshots)
  else localStaging.value
}
