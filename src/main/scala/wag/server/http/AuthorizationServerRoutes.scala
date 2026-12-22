package wag.server.http

import cats.effect.Concurrent
import cats.syntax.all.*
import com.github.plokhotnyuk.jsoniter_scala.core.*
import com.github.plokhotnyuk.jsoniter_scala.macros.*
import org.http4s.dsl.Http4sDsl
import org.http4s.headers.`Retry-After`
import org.http4s.{Charset, Headers, HttpRoutes, MediaType, Method, Response, Status, Uri, UrlForm}

import wag.model.{ByteLimit, Scope}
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

  // RFC 6749 section 5.1: token responses MUST NOT be cached. Pragma is for HTTP/1.0 caches.
  private val noStore = Headers("Cache-Control" -> "no-store", "Pragma" -> "no-cache")

  private def success[F[_]](t: TokenResponse): Response[F] =
    Response[F](Status.Ok).withEntity(TokenBody.from(t)).putHeaders(noStore)

  private def error[F[_]](e: OAuthError): Response[F] = {
    val response = Response[F](Status.fromInt(e.status).getOrElse(Status.BadRequest))
      .withEntity(ErrorBody.from(e))
      .putHeaders(noStore)
    // RFC 9110 section 10.2.3: whole seconds, rounded up so the client never comes back early.
    e.retryAfter.fold(response) { d =>
      response.putHeaders(`Retry-After`.unsafeFromLong(math.max(1L, (d.toMillis + 999) / 1000)))
    }
  }

  /** A successful token response as it is sent (RFC 6749 section 5.1). */
  private final case class TokenBody(accessToken: String, tokenType: String, expiresIn: Long, scope: String)

  private object TokenBody {
    given codec: JsonValueCodec[TokenBody] =
      JsonCodecMaker.make(CodecMakerConfig.withFieldNameMapper(JsonCodecMaker.enforce_snake_case))

    def from(t: TokenResponse): TokenBody =
      TokenBody(t.accessToken.value, t.tokenType, t.expiresIn, Scope.render(t.scope))
  }

  /** An error response as it is sent (RFC 6749 section 5.2). */
  private final case class ErrorBody(error: String, errorDescription: String, errorUri: Option[String])

  private object ErrorBody {
    given codec: JsonValueCodec[ErrorBody] =
      JsonCodecMaker.make(CodecMakerConfig.withFieldNameMapper(JsonCodecMaker.enforce_snake_case))

    def from(e: OAuthError): ErrorBody = ErrorBody(e.error.value, replaceDisallowedChars(e.description), e.uri)

    /** RFC 6749 section 5.2: `error_description` MUST NOT include characters outside %x20-21 / %x23-5B / %x5D-7E. A
      * description can quote the assertion, so the others, `"` and `\\` included, are written as '?'. That also keeps
      * half a surrogate pair, on which jsoniter throws, out of the JSON.
      */
    private def replaceDisallowedChars(s: String): String =
      s.map(c => if (c >= 0x20 && c <= 0x7e && c != '"' && c != '\\') c else '?')
  }
}
