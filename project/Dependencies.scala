import sbt._

object Dependencies {
  private object Version {
    val munit           = "1.3.7"
    val munitCatsEffect = "2.2.1"
    val catsEffect      = "3.7.1"
    val http4s          = "0.23.39"
    val jsoniter        = "2.45.0"
    val nimbusJoseJwt   = "10.11"
    val kindlings       = "0.4.1"
    val iron            = "3.4.1"
  }

  lazy val munit           = "org.scalameta" %% "munit"             % Version.munit
  lazy val munitCatsEffect = "org.typelevel" %% "munit-cats-effect" % Version.munitCatsEffect

  lazy val catsEffect   = "org.typelevel" %% "cats-effect"   % Version.catsEffect
  lazy val http4sDsl    = "org.http4s"    %% "http4s-dsl"    % Version.http4s
  lazy val http4sClient = "org.http4s"    %% "http4s-client" % Version.http4s

  // JSON. The macros write the codecs while compiling, so they are not needed at run time.
  private def jsoniter(a: String) = "com.github.plokhotnyuk.jsoniter-scala" %% s"jsoniter-scala-$a" % Version.jsoniter

  lazy val jsoniterCore   = jsoniter("core")
  lazy val jsoniterMacros = jsoniter("macros")

  // Refined types for the domain model.
  lazy val iron = "io.github.iltotore" %% "iron" % Version.iron

  // JOSE / JWT: parsing, signing and verifying. The WAG rules live in this project.
  lazy val nimbusJoseJwt = "com.nimbusds" % "nimbus-jose-jwt" % Version.nimbusJoseJwt

  // Kindlings: type class derivation, with support for iron types.
  private def kindlings(a: String) = "com.kubuszok" %% s"kindlings-$a" % Version.kindlings

  lazy val kindlingsPureconfigDerivation = kindlings("pureconfig-derivation")
  lazy val kindlingsIronIntegration      = kindlings("iron-integration")
}
