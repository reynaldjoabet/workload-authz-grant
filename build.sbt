import Dependencies._

ThisBuild / scalaVersion := "3.9.0"
ThisBuild / version      := "0.1.0-SNAPSHOT"

ThisBuild / scalacOptions := Seq(
  "-encoding",
  "UTF-8",
  "-no-indent",
  "-deprecation",
  "-feature",
  "-unchecked",
  // "-Werror",
  // "-Wunused:all",
  "-Wvalue-discard",
  "-Wnonunit-statement",
  "-language:strictEquality",
  "-Xcheck-macros",
  "-Xmax-inlines:64"
)

lazy val root = (project in file("."))
  .settings(
    name := "workload-authz-grant",
    libraryDependencies ++= Seq(
      catsEffect,
      http4sDsl,
      http4sClient,
      http4sCirce,
      circeCore,
      circeParser,
      iron,
      nimbusJoseJwt,
      kindlingsJsoniterJson,
      kindlingsJsoniterDerivation,
      kindlingsPureconfigDerivation,
      kindlingsCirceDerivation,
      kindlingsIronIntegration,
      kindlingsNeotypeIntegration,
      kindlingsNewtypeIntegration,
      kindlingsRefinedIntegration,
      munit           % Test,
      munitCatsEffect % Test
    )
  )
