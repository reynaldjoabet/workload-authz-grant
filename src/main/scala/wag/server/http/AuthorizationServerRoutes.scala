package wag.server.http

import cats.effect.Concurrent
import cats.syntax.all.*
import com.github.plokhotnyuk.jsoniter_scala.core.*
import com.github.plokhotnyuk.jsoniter_scala.macros.*
import java.nio.charset.StandardCharsets.UTF_8
import org.http4s.dsl.Http4sDsl
import org.http4s.{HttpRoutes, Method, Response, Status, Uri, UrlForm}

import wag.model.Scope
import wag.server.metadata.AuthorizationServerMetadata
import wag.server.token.{OAuthError, TokenEndpoint, TokenResponse}

/** `POST /token` and `GET /.well-known/oauth-authorization-server`. */
object AuthorizationServerRoutes {
  import JsoniterEntityCodec.given

  // The http4s DSL matches methods and paths with ==, which strictEquality refuses otherwise.
  private given CanEqual[Method, Method]     = CanEqual.derived
  private given CanEqual[Uri.Path, Uri.Path] = CanEqual.derived

  def apply[F[_]: Concurrent](endpoint: TokenEndpoint[F], metadata: AuthorizationServerMetadata): HttpRoutes[F] = {
    val dsl = Http4sDsl[F]
    import dsl.*

    HttpRoutes.of[F] {
      case req @ POST -> Root / "token" =>
        req.attemptAs[UrlForm].value.flatMap {
          case Left(_) =>
            error[F](OAuthError.invalidRequest("body must be application/x-www-form-urlencoded")).pure[F]
          case Right(form) =>
            val params = form.values.view.mapValues(_.toList).toMap
            endpoint.handle(params).map {
              case Right(token) => success[F](token)
              case Left(err)    => error[F](err)
            }
        }

      case GET -> Root / ".well-known" / "oauth-authorization-server" =>
        Ok(metadata)
    }
  }

  // RFC 6749 section 5.1: token responses MUST NOT be cached.
  private def success[F[_]](t: TokenResponse): Response[F] =
    Response[F](Status.Ok)
      .withEntity(TokenBody.from(t))
      .putHeaders("Cache-Control" -> "no-store")

  private def error[F[_]](e: OAuthError): Response[F] =
    Response[F](Status.fromInt(e.status).getOrElse(Status.BadRequest))
      .withEntity(ErrorBody.from(e))
      .putHeaders("Cache-Control" -> "no-store")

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

    def from(e: OAuthError): ErrorBody = ErrorBody(e.error.value, wellFormed(e.description), e.uri)

    // A description can quote the assertion, and jsoniter throws on half a surrogate pair. This turns one into '?'.
    private def wellFormed(s: String): String = new String(s.getBytes(UTF_8), UTF_8)
  }
}
