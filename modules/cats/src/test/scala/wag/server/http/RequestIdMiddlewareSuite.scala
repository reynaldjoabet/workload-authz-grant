package wag.server.http

import cats.effect.IO
import cats.syntax.all.*
import munit.CatsEffectSuite
import org.http4s.implicits.*
import org.http4s.{HttpApp, InvalidMessageBodyFailure, Method, Request, Response, Status}
import org.typelevel.ci.CIString
import org.typelevel.log4cats.LoggerFactory
import org.typelevel.log4cats.testing.TestingLoggerFactory
import org.typelevel.log4cats.testing.TestingLoggerFactory.{Error, Info, LogMessage, Warn}

class RequestIdMiddlewareSuite extends CatsEffectSuite {

  private val ServiceLogger = "service"

  /** Answers with the status in the path, after logging a line of its own from another fiber. */
  private def app(logs: LoggerFactory[IO]): HttpApp[IO] = {
    val logger = logs.getLoggerFromName(ServiceLogger)
    HttpApp[IO] { request =>
      logger.info(Map("step" -> "1"))("Working").start.flatMap(_.joinWithNever) *>
        (request.uri.path.renderString match {
          case "/crash"  => IO.raiseError(IllegalStateException("database password is hunter2"))
          case "/decode" => IO.raiseError(InvalidMessageBodyFailure("not a number"))
          case path      => IO.pure(Response[IO](Status.fromInt(path.drop(1).toInt).fold(throw _, identity)))
        })
    }
  }

  private def withApp[A](use: (HttpApp[IO], IO[Vector[LogMessage]]) => IO[A]): IO[A] = {
    val logs                = TestingLoggerFactory.atomic[IO]()
    given LoggerFactory[IO] = logs
    RequestIdMiddleware.make[IO].flatMap(ids => use(ids(app(ids.loggerFactory)), logs.logged))
  }

  private def get(path: String, id: Option[String] = None): Request[IO] = {
    val request = Request[IO](Method.GET, uri"/".withPath(org.http4s.Uri.Path.unsafeFromString(path)))
    id.fold(request)(value => request.putHeaders(RequestId.HeaderName -> value))
  }

  private def idOf(response: Response[IO]): Option[String] =
    response.headers.get(CIString(RequestId.HeaderName)).map(_.head.value)

  test("the caller's id is sent back, and is on every line logged for the request") {
    withApp { (app, logged) =>
      for {
        response <- app.run(get("/200", Some("web-1")))
        lines    <- logged
      } yield {
        assertEquals(idOf(response), Some("web-1"))
        assertEquals(
          lines.map(l => (l.loggerName, l.ctx)),
          Vector((ServiceLogger, Map("step" -> "1", "requestId" -> "web-1")))
        )
      }
    }
  }

  test("a request without an id, or with one that is not safe to log, gets a new one") {
    withApp { (app, _) =>
      List(get("/200"), get("/200"), get("/200", Some("a b")), get("/200", Some("a" * 129))).traverse(app.run).map {
        rs =>
          val ids = rs.flatMap(idOf)
          assertEquals(ids.distinct.size, 4)
          assert(ids.forall(_.length == 36), ids)
      }
    }
  }

  test("requests answered at the same time keep their own ids") {
    val ids = (1 to 50).toList.map(n => s"r$n")
    withApp { (app, logged) =>
      for {
        responses <- ids.parTraverse(id => app.run(get("/200", Some(id))))
        lines     <- logged
      } yield {
        assertEquals(responses.flatMap(idOf), ids)
        assertEquals(lines.flatMap(_.ctx.get("requestId")).sorted.toList, ids.sorted)
      }
    }
  }

  test("a refused request is logged as INFO and a failed one as WARN, without the query") {
    withApp { (app, logged) =>
      for {
        _     <- app.run(get("/404", Some("a")).withUri(uri"/404?assertion=secret"))
        _     <- app.run(get("/503", Some("b")))
        lines <- logged.map(_.filter(_.loggerName == RequestIdMiddleware.LoggerName))
      } yield assertEquals(
        lines,
        Vector(
          Info(
            RequestIdMiddleware.LoggerName,
            "Request refused",
            None,
            Map("method" -> "GET", "path" -> "/404", "status" -> "404", "requestId" -> "a")
          ),
          Warn(
            RequestIdMiddleware.LoggerName,
            "Request failed",
            None,
            Map("method" -> "GET", "path" -> "/503", "status" -> "503", "requestId" -> "b")
          )
        )
      )
    }
  }

  test("a line break in the path stays encoded in the log") {
    withApp { (app, logged) =>
      val ids = Request[IO](Method.GET, org.http4s.Uri.unsafeFromString("/404%0AERROR%20forged"))
      app.run(ids).attempt *> logged.map { lines =>
        val paths = lines.flatMap(_.ctx.get("path"))
        assertEquals(paths, Vector("/404%0AERROR%20forged"))
      }
    }
  }

  test("an exception is an empty 500 with the id, and its cause is only in the log") {
    withApp { (app, logged) =>
      for {
        response <- app.run(get("/crash", Some("c")))
        body     <- response.as[String]
        errors   <- logged.map(_.collect { case e: Error => e })
      } yield {
        assertEquals((response.status, idOf(response), body), (Status.InternalServerError, Some("c"), ""))
        assertEquals(errors.map(_.ctx.get("requestId")), Vector(Some("c")))
        assert(errors.flatMap(_.throwOpt).exists(_.getMessage.contains("hunter2")))
      }
    }
  }

  test("a request http4s cannot decode keeps its own status") {
    withApp((app, _) => app.run(get("/decode")).map(r => assertEquals(r.status, Status.UnprocessableContent)))
  }
}
