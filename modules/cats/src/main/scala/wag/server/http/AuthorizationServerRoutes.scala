package wag.server.http

import cats.effect.Concurrent
import cats.syntax.all.*
import org.http4s.dsl.Http4sDsl
import org.http4s.headers.`Retry-After`
import org.http4s.{Charset, Headers, HttpRoutes, MediaType, Method, Response, Status, Uri, UrlForm}

import wag.model.ByteLimit
import wag.server.metadata.AuthorizationServerMetadata
import wag.server.token.{OAuthError, TokenEndpoint, TokenResponse}

/** `POST /token` and `GET /.well-known/oauth-authorization-server`.
  *
  * Serve it over TLS: the token request and response both carry bearer credentials (RFC 6749 section 1.6).
  */
object AuthorizationServerRoutes {
  import JsoniterEntityCodec.given

  // The http4s DSL matches methods and paths with ==, which strictEquality refuses otherwise.
  private given CanEqual[Method, Method]       = CanEqual.derived
  private given CanEqual[Uri.Path, Uri.Path]   = CanEqual.derived
  private given CanEqual[MediaType, MediaType] = CanEqual.derived

  /** @param maxBodyBytes
    *   the largest token request body read; a larger one is refused with 413 before it is read in full
    */
  def apply[F[_]: Concurrent](
      endpoint: TokenEndpoint[F],
      metadata: AuthorizationServerMetadata,
      maxBodyBytes: ByteLimit = ByteLimit(64 * 1024)
  ): HttpRoutes[F] = {
    val dsl = Http4sDsl[F]
    import dsl.*

    HttpRoutes.of[F] {
      case req @ POST -> Root / "token" =>
        // RFC 6749 section 3.2: the parameters are sent as application/x-www-form-urlencoded.
        if (!req.contentType.exists(_.mediaType == MediaType.application.`x-www-form-urlencoded`))
          error[F](OAuthError.invalidRequest("body must be application/x-www-form-urlencoded")).pure[F]
        else
          req.body.take(maxBodyBytes + 1L).compile.to(Array).flatMap { bytes =>
            if (bytes.length > maxBodyBytes)
              error[F](OAuthError.invalidRequest("request body is too large").copy(status = 413)).pure[F]
            else {
              val charset = req.charset.getOrElse(Charset.`UTF-8`)
              UrlForm.decodeString(charset)(String(bytes, charset.nioCharset)) match {
                case Left(_)     => error[F](OAuthError.invalidRequest("body is not a valid form")).pure[F]
                case Right(form) =>
                  endpoint.handle(form.values.view.mapValues(_.toList).toMap).map {
                    case Right(token) => success[F](token)
                    case Left(err)    => error[F](err)
                  }
              }
            }
          }

      case GET -> Root / ".well-known" / "oauth-authorization-server" =>
        Ok(metadata)
    }
  }

  private val noStore = Headers(TokenEndpointHeaders.NoStore)

  private def success[F[_]](t: TokenResponse): Response[F] =
    Response[F](Status.Ok).withEntity(TokenBody.from(t)).putHeaders(noStore)

  private def error[F[_]](e: OAuthError): Response[F] = {
    val response = Response[F](Status.fromInt(e.status).getOrElse(Status.BadRequest))
      .withEntity(ErrorBody.from(e))
      .putHeaders(noStore)
    e.retryAfter.fold(response) { d =>
      response.putHeaders(`Retry-After`.unsafeFromLong(TokenEndpointHeaders.retryAfterSeconds(d)))
    }
  }
}
