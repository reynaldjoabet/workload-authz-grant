package wag.server.http

import cats.effect.std.{SecureRandom, UUIDGen}
import cats.effect.{Async, IOLocal, LiftIO}
import cats.mtl.Local
import cats.syntax.all.*
import org.http4s.{Header, HttpApp, MessageFailure, Request, Response, Status}
import org.typelevel.ci.CIString
import org.typelevel.log4cats.{LoggerFactory, SelfAwareStructuredLogger}

/** Gives every request a [[RequestId]]: the caller's `X-Request-Id`, or a new one. It is sent back in the response, 404
  * and 500 included, and added to every line logged through [[loggerFactory]] while the request is answered.
  *
  * It also logs what a caller may ask about, with the method, path and status in the context: a refused request (4xx,
  * INFO) and a failed one (5xx, WARN). An exception is logged with its cause (ERROR), and the caller gets an empty 500.
  * Queries, headers and bodies are never logged: they can carry credentials.
  *
  * Build it with [[RequestIdMiddleware.make]].
  */
final class RequestIdMiddleware[F[_]: Async] private (
    current: Local[F, Option[RequestId]],
    underlying: LoggerFactory[F],
    uuids: UUIDGen[F]
) {

  /** The logger factory it was made with, whose lines also have the current request's id. Give it to the services that
    * answer requests.
    */
  val loggerFactory: LoggerFactory[F] = RequestIdLoggerFactory[F](current.ask, underlying)

  private val logger: SelfAwareStructuredLogger[F] = loggerFactory.getLoggerFromName(RequestIdMiddleware.LoggerName)

  /** Wrap the whole application, after `orNotFound`, so that no response is without an id. */
  def apply(app: HttpApp[F]): HttpApp[F] = HttpApp[F] { request =>
    idOf(request).flatMap { id =>
      current
        .scope(app.run(request).flatTap(logRefusal(request, _)).handleErrorWith(failed(request, _)))(Some(id))
        .map(_.putHeaders(Header.Raw(HeaderName, id)))
    }
  }

  private val HeaderName = CIString(RequestId.HeaderName)

  private def idOf(request: Request[F]): F[RequestId] =
    RequestId
      .fromHeader(request.headers.get(HeaderName).map(_.head.value))
      .fold(uuids.randomUUID.map(RequestId.fromUuid))(_.pure[F])

  private def logRefusal(request: Request[F], response: Response[F]): F[Unit] = {
    val context = details(request, response.status)
    if (response.status.code >= 500) logger.warn(context)("Request failed")
    else logger.info(context)("Request refused").whenA(response.status.code >= 400)
  }

  private def failed(request: Request[F], error: Throwable): F[Response[F]] = error match {
    // http4s raises these for a request it cannot decode; they know their own answer.
    case refusal: MessageFailure =>
      val response = refusal.toHttpResponse[F](request.httpVersion)
      logRefusal(request, response).as(response)
    case _ =>
      val response = Response[F](Status.InternalServerError)
      logger.error(details(request, response.status), error)("Request failed unexpectedly").as(response)
  }

  private def details(request: Request[F], status: Status): Map[String, String] =
    Map("method" -> request.method.name, "path" -> request.uri.path.renderString, "status" -> status.code.toString)
}

object RequestIdMiddleware {

  /** Uses the `LoggerFactory` in scope for its own lines and behind `loggerFactory`. */
  def make[F[_]: {Async, LiftIO, LoggerFactory}]: F[RequestIdMiddleware[F]] =
    for {
      current <- IOLocal(Option.empty[RequestId]).to[F]
      random  <- SecureRandom.javaSecuritySecureRandom[F]
    } yield new RequestIdMiddleware[F](
      current.asLocal[F],
      LoggerFactory[F],
      UUIDGen.fromSecureRandom(using summon, random)
    )

  private[http] val LoggerName = "wag.server.http.RequestIdMiddleware"
}
