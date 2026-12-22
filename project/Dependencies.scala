import sbt._

object Dependencies {
  private object Version {
    val munit           = "1.3.7"
    val munitCatsEffect = "2.2.1"
    val catsEffect      = "3.7.1"
    val http4s          = "0.23.39"
    val jsoniter        = "2.45.0"
    val nimbusJoseJwt   = "10.11"
    val iron            = "3.4.1"
    val log4cats        = "2.8.0"
    val zio             = "2.1.28"
    val zioHttp         = "3.12.1"
  }

  lazy val munit           = "org.scalameta" %% "munit"             % Version.munit
  lazy val munitCatsEffect = "org.typelevel" %% "munit-cats-effect" % Version.munitCatsEffect

  lazy val catsEffect   = "org.typelevel" %% "cats-effect"   % Version.catsEffect
  lazy val http4sDsl    = "org.http4s"    %% "http4s-dsl"    % Version.http4s
  lazy val http4sClient = "org.http4s"    %% "http4s-client" % Version.http4s

  lazy val zioCore        = "dev.zio" %% "zio"              % Version.zio
  lazy val zioTest        = "dev.zio" %% "zio-test"         % Version.zio
  lazy val zioTestSbt     = "dev.zio" %% "zio-test-sbt"     % Version.zio
  lazy val zioHttp        = "dev.zio" %% "zio-http"         % Version.zioHttp
  lazy val zioHttpTestkit = "dev.zio" %% "zio-http-testkit" % Version.zioHttp

  // JSON. The macros write the codecs while compiling, so they are not needed at run time.
  private def jsoniter(a: String) = "com.github.plokhotnyuk.jsoniter-scala" %% s"jsoniter-scala-$a" % Version.jsoniter

  lazy val jsoniterCore   = jsoniter("core")
  lazy val jsoniterMacros = jsoniter("macros")

  // Refined types for the domain model.
  lazy val iron = "io.github.iltotore" %% "iron" % Version.iron

  // jsoniter codecs for refined types, which check what they read. Needs `import io.github.iltotore.iron.jsoniter.given`.
  lazy val ironJsoniter = "io.github.iltotore" %% "iron-jsoniter" % Version.iron

  // Logging in the cats module: the API only. ZIO has its own. Applications choose the backend, e.g. log4cats-slf4j with Logback.
  lazy val log4catsCore    = "org.typelevel" %% "log4cats-core"    % Version.log4cats
  lazy val log4catsTesting = "org.typelevel" %% "log4cats-testing" % Version.log4cats

  // JOSE / JWT: parsing, signing and verifying. The WAG rules live in this project.
  lazy val nimbusJoseJwt = "com.nimbusds" % "nimbus-jose-jwt" % Version.nimbusJoseJwt
}
