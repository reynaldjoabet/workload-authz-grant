package wag.server.http

import zio.http.{Body, Method, Request, Response, Routes, Status, URL, handler, trailing}
import zio.test.{Spec, ZIOSpecDefault, ZTestLogger, assertTrue}
import zio.{LogLevel, UIO, ZIO}

object RequestIdMiddlewareSpec extends ZIOSpecDefault {

  private given CanEqual[LogLevel, LogLevel] = CanEqual.derived

  /** Each route logs a line of its own, from another fiber, before it answers. */
  private val routes: Routes[Any, Nothing] = {
    val work = ZIO.logInfo("Working").fork.flatMap(_.join)
    Routes(
      Method.GET / "ok"          -> handler(work.as(Response.ok)),
      Method.GET / "refused"     -> handler(work *> ZIO.fail(Response.status(Status.BadRequest))),
      Method.GET / "unavailable" -> handler(work.as(Response.status(Status.ServiceUnavailable))),
      Method.GET / "crash"       -> handler(work *> ZIO.dieMessage("database password is hunter2").as(Response.ok))
    ) @@ RequestIdMiddleware
  }

  /** The routes as a server has them: `Server.install` adds them to an empty `Routes`, and keeps only its not-found
    * handler.
    */
  private def installed(app: Routes[Any, Nothing]): Routes[Any, Nothing] = Routes.empty ++ app

  private def get(path: String, id: Option[String], app: Routes[Any, Nothing] = routes): UIO[Response] = {
    val request = Request.get(URL.decode(path).fold(throw _, identity))
    ZIO.scoped(installed(app).runZIO(id.fold(request)(request.addHeader(RequestId.HeaderName, _))))
  }

  private def idOf(response: Response): Option[String] = response.headers.get(RequestId.HeaderName)

  /** The level, text and annotations of each line with this message. */
  private def logged(message: String): UIO[List[(LogLevel, Map[String, String])]] =
    ZTestLogger.logOutput.map(_.toList.filter(_.message() == message).map(l => (l.logLevel, l.annotations)))

  def spec: Spec[Any, Any] = suite("RequestIdMiddleware")(
    test("the caller's id is sent back, and is on every line logged for the request") {
      for {
        response <- get("/ok", Some("web-1"))
        lines    <- logged("Working")
      } yield assertTrue(
        idOf(response) == Some("web-1"),
        lines.map(_._2) == List(Map("requestId" -> "web-1"))
      )
    },
    test("a request without an id, or with one that is not safe to log, gets a new one") {
      ZIO.foreach(List(None, None, Some("a b"), Some("a" * 129)))(get("/ok", _)).map { responses =>
        val ids = responses.flatMap(idOf)
        assertTrue(ids.distinct.size == 4, ids.forall(_.length == 36))
      }
    },
    test("requests answered at the same time keep their own ids") {
      val ids = (1 to 50).toList.map(n => s"r$n")
      for {
        responses <- ZIO.foreachPar(ids)(id => get("/ok", Some(id)))
        lines     <- logged("Working")
      } yield assertTrue(
        responses.flatMap(idOf) == ids,
        lines.flatMap(_._2.get("requestId")).sorted == ids.sorted
      )
    },
    test("a refused request is logged as INFO and a failed one as WARN, without the query") {
      for {
        refused <- get("/refused?assertion=secret", Some("a"))
        failed  <- get("/unavailable", Some("b"))
        unknown <- get("/nothing%0Ahere", Some("c"))
        info    <- logged("Request refused")
        warn    <- logged("Request failed")
      } yield assertTrue(
        List(refused, failed, unknown).map(_.status.code) == List(400, 503, 404),
        List(refused, failed, unknown).flatMap(idOf) == List("a", "b", "c"),
        info == List(
          (LogLevel.Info, Map("requestId" -> "a", "method" -> "GET", "path" -> "/refused", "status" -> "400")),
          (LogLevel.Info, Map("requestId" -> "c", "method" -> "GET", "path" -> "/nothing%0Ahere", "status" -> "404"))
        ),
        warn == List(
          (LogLevel.Warning, Map("requestId" -> "b", "method" -> "GET", "path" -> "/unavailable", "status" -> "503"))
        )
      )
    },
    test("an application's own catch-all still answers, for the methods it has") {
      def catching(method: Method) =
        Routes(method / trailing -> handler(Response.status(Status.Gone))) @@ RequestIdMiddleware
      def post(app: Routes[Any, Nothing]) = ZIO.scoped(installed(app).runZIO(Request.post("/any/path", Body.empty)))
      for {
        ownGet    <- get("/any/path", Some("e"), catching(Method.GET))
        otherwise <- post(catching(Method.GET))
        ownAny    <- post(catching(Method.ANY))
      } yield assertTrue(
        List(ownGet, otherwise, ownAny).map(_.status.code) == List(410, 404, 410),
        List(ownGet, otherwise, ownAny).forall(idOf(_).isDefined)
      )
    },
    test("a defect is an empty 500 with the id, and its cause is only in the log") {
      for {
        response <- get("/crash", Some("d"))
        body     <- response.body.asString
        lines    <- ZTestLogger.logOutput.map(_.filter(_.logLevel == LogLevel.Error))
      } yield assertTrue(
        response.status.code == 500,
        idOf(response) == Some("d"),
        body.isEmpty,
        lines.map(_.annotations.get("requestId")).toList == List(Some("d")),
        lines.exists(_.cause.prettyPrint.contains("hunter2"))
      )
    }
  )
}
