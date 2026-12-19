package wag.server.http

import cats.effect.Concurrent
import cats.syntax.all.*
import io.circe.Json
import org.http4s.circe.*
import org.http4s.dsl.Http4sDsl
import org.http4s.{HttpRoutes, Method, Response, Status, Uri, UrlForm}

import wag.model.ScopeToken
import wag.server.token.{OAuthError, TokenEndpoint, TokenResponse}

/** `POST /token` and `GET /.well-known/oauth-authorization-server`. */
object AuthorizationServerRoutes {

  // The http4s DSL matches methods and paths with ==, which strictEquality refuses otherwise.
  private given CanEqual[Method, Method]     = CanEqual.derived
  private given CanEqual[Uri.Path, Uri.Path] = CanEqual.derived

  def apply[F[_]: Concurrent](endpoint: TokenEndpoint[F], metadata: Json): HttpRoutes[F] = {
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
      .withEntity(
        Json.fromFields(
          List(
            "access_token" -> Json.fromString(t.accessToken.value),
            "token_type"   -> Json.fromString(t.tokenType),
            "expires_in"   -> Json.fromLong(t.expiresIn),
            "scope"        -> Json.fromString(ScopeToken.render(t.scope))
          )
        )
      )
      .putHeaders("Cache-Control" -> "no-store")

  private def error[F[_]](e: OAuthError): Response[F] =
    Response[F](Status.fromInt(e.status).getOrElse(Status.BadRequest))
      .withEntity(
        Json.fromFields(
          List("error" -> Json.fromString(e.error.value), "error_description" -> Json.fromString(e.description)) ++
            e.uri.map(u => "error_uri" -> Json.fromString(u.value))
        )
      )
      .putHeaders("Cache-Control" -> "no-store")
}
