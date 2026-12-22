package wag.server.http

import java.nio.charset.StandardCharsets.UTF_8
import zio.http.{Handler, Header, Method, Middleware, Request, Response, Route, Routes, Status, handler, trailing}
import zio.{Random, UIO, URIO, ZIO}

/** Gives every request a [[RequestId]]: the caller's `X-Request-Id`, or a new one. It is sent back in the response, 404
  * and 500 included, and is an annotation of every line logged while the request is answered.
  *
  * It also logs what a caller may ask about, annotated with the method, path and status: a refused request (4xx, INFO)
  * and a failed one (5xx, WARN). A defect is logged with its cause (ERROR), and the caller gets an empty 500. Queries,
  * headers and bodies are never logged: they can carry credentials.
  *
  * Apply it last, to all the routes: `(routes ++ others) @@ RequestIdMiddleware`.
  */
object RequestIdMiddleware extends Middleware[Any] {

  def apply[Env1 <: Any, Err](routes: Routes[Env1, Err]): Routes[Env1, Err] =
    withNotFoundRoutes(routes).transform[Env1] { inner =>
      Handler.scoped[Env1](handler((request: Request) => answer(request, inner(request).merge)))
    }

  private val AnsweredMethods =
    List(Method.GET, Method.POST, Method.PUT, Method.PATCH, Method.DELETE, Method.OPTIONS, Method.TRACE, Method.CONNECT)

  /** The routes, and one per method that gives their own answer to any other path. `Server.install` drops the not-found
    * handler of the routes it is given, so without these a 404 would have no id.
    *
    * There is none for HEAD: it would come before the GET routes that a server with `generateHeadRoutes` answers HEAD
    * with. A path the application catches itself is left to it.
    */
  private def withNotFoundRoutes[R, Err](routes: Routes[R, Err]): Routes[R, Err] = {
    val caught  = routes.routes.map(_.routePattern).filter(_.pathCodec.render == trailing.render).map(_.method)
    val missing = AnsweredMethods.filterNot(m => caught.exists(_.matches(m))).map(_ / trailing)
    Routes.fromIterable(missing.map(Route.handledIgnoreParams(_)(routes.notFound))) ++ routes
  }

  private def answer[R](request: Request, response: URIO[R, Response]): URIO[R, Response] =
    idOf(request).flatMap { id =>
      ZIO
        .logAnnotate(RequestId.LogKey, id) {
          response
            .tap(logRefusal(request, _))
            .tapDefect(cause =>
              ZIO.logErrorCause("Request failed unexpectedly", cause) @@ details(request, Status.InternalServerError)
            )
            .catchAllDefect(_ => ZIO.succeed(Response.status(Status.InternalServerError)))
        }
        .map(_.addHeader(Header.Custom(RequestId.HeaderName, id)))
    }

  private def idOf(request: Request): UIO[RequestId] =
    RequestId
      .fromHeader(request.headers.get(RequestId.HeaderName))
      .fold(Random.nextUUID.map(RequestId.fromUuid))(ZIO.succeed(_))

  private def logRefusal(request: Request, response: Response): UIO[Unit] =
    if (response.status.code >= 500) ZIO.logWarning("Request failed") @@ details(request, response.status)
    else
      (ZIO.logInfo("Request refused") @@ details(request, response.status))
        .when(response.status.code >= 400)
        .unit

  /** The path in printable ASCII. zio-http decodes it and leaves a line break decoded, so a caller could otherwise
    * start a log line of their own with `%0A`.
    */
  private def loggablePath(request: Request): String =
    request.path.encode
      .getBytes(UTF_8)
      .map(b => if (b > 0x20 && b < 0x7f) b.toChar.toString else f"%%${b & 0xff}%02X")
      .mkString

  private def details(request: Request, status: Status) =
    LogContext.kv("method" -> request.method.name, "path" -> loggablePath(request), "status" -> status.code)
}
