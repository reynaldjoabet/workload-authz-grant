import sbt._

object Dependencies {
  private object Version {
    val munit           = "1.3.7"
    val munitCatsEffect = "2.2.1"
    val catsEffect      = "3.7.1"
    val http4s          = "0.23.39"
    val circe           = "0.14.17"
    val nimbusJoseJwt   = "10.11"
    val kindlings       = "0.4.1"
    val iron            = "3.4.1"
  }

  lazy val munit           = "org.scalameta" %% "munit"             % Version.munit
  lazy val munitCatsEffect = "org.typelevel" %% "munit-cats-effect" % Version.munitCatsEffect

  lazy val catsEffect   = "org.typelevel" %% "cats-effect"   % Version.catsEffect
  lazy val http4sDsl    = "org.http4s"    %% "http4s-dsl"    % Version.http4s
  lazy val http4sClient = "org.http4s"    %% "http4s-client" % Version.http4s
  lazy val http4sCirce  = "org.http4s"    %% "http4s-circe"  % Version.http4s
  lazy val circeCore    = "io.circe"      %% "circe-core"    % Version.circe
  lazy val circeParser  = "io.circe"      %% "circe-parser"  % Version.circe

  // Refined types for the domain model.
  lazy val iron = "io.github.iltotore" %% "iron" % Version.iron

  // JOSE / JWT: parsing, signing and verifying. The WAG rules live in this project.
  lazy val nimbusJoseJwt = "com.nimbusds" % "nimbus-jose-jwt" % Version.nimbusJoseJwt

  // Kindlings: type class derivation and newtype-library integrations.
  private def kindlings(a: String) = "com.kubuszok" %% s"kindlings-$a" % Version.kindlings

  lazy val kindlingsJsoniterJson         = kindlings("jsoniter-json")
  lazy val kindlingsJsoniterDerivation   = kindlings("jsoniter-derivation")
  lazy val kindlingsPureconfigDerivation = kindlings("pureconfig-derivation")
  lazy val kindlingsCirceDerivation      = kindlings("circe-derivation")
  lazy val kindlingsIronIntegration      = kindlings("iron-integration")
  lazy val kindlingsNeotypeIntegration   = kindlings("neotype-integration")
  lazy val kindlingsNewtypeIntegration   = kindlings("newtype-integration")
  lazy val kindlingsRefinedIntegration   = kindlings("refined-integration")
}
