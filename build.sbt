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
  "-Werror",
  "-Wunused:all",
  "-Wvalue-discard",
  "-Wnonunit-statement",
  "-language:strictEquality",
  "-Xcheck-macros",
  "-Xmax-inlines:64"
)

// The storage tests start a PostgreSQL in Docker that is removed when their JVM ends, so they get one of their own:
// sbt's keeps running.
lazy val postgresTests = Seq(
  Test / fork := true,
  libraryDependencies ++= Seq(postgresql % Test, testcontainersPostgres % Test)
)

// The rules of the draft live in core, once. cats and zio run them with an effect library and an HTTP library, and
// neither depends on the other, so an application gets only the one it uses.
lazy val root = (project in file("."))
  .aggregate(core, cats, zio, authlete)
  .settings(
    name           := "workload-authz-grant",
    publish / skip := true
  )

lazy val core = (project in file("modules/core"))
  .settings(
    postgresTests,
    name := "workload-authz-grant-core",
    libraryDependencies ++= Seq(
      jsoniterCore,
      jsoniterMacros % "compile-internal",
      iron,
      ironJsoniter,
      nimbusJoseJwt,
      munit % Test
    )
  )

// cats-effect, http4s and log4cats. The SQL libraries are Optional: an application that uses this module gets them only
// if it adds them itself.
lazy val cats = (project in file("modules/cats"))
  .dependsOn(core % "compile->compile;test->test")
  .settings(
    postgresTests,
    name := "workload-authz-grant-cats",
    libraryDependencies ++= Seq(
      catsEffect,
      http4sDsl,
      http4sClient,
      log4catsCore,
      doobieCore      % Optional,
      doobiePostgres  % Optional,
      ironDoobie      % Optional,
      skunk           % Optional,
      ironSkunk       % Optional,
      munitCatsEffect % Test,
      log4catsTesting % Test
    )
  )

// ZIO and zio-http. The SQL libraries are Optional here too.
lazy val zio = (project in file("modules/zio"))
  .dependsOn(core % "compile->compile;test->test")
  .settings(
    postgresTests,
    name := "workload-authz-grant-zio",
    libraryDependencies ++= Seq(
      zioCore,
      zioStreams,
      zioHttp,
      magnumZio      % Optional,
      quillJdbcZio   % Optional,
      zioTest        % Test,
      zioTestSbt     % Test,
      zioHttpTestkit % Test
    )
  )

// A token endpoint that leaves the WAG checks to Authlete's servers, instead of making them with core. In ZIO; it takes
// the refined types from core, and the HTTP client and form reading from zio.
lazy val authlete = (project in file("modules/authlete"))
  .dependsOn(zio % "compile->compile;test->test")
  .settings(
    name := "workload-authz-grant-authlete",
    libraryDependencies ++= Seq(
      authleteJavaCommon,
      zioTest        % Test,
      zioTestSbt     % Test,
      zioHttpTestkit % Test
    )
  )
