package wag.server.token

import cats.data.EitherT
import cats.effect.Sync
import cats.syntax.all.*

import wag.model.*
import wag.server.AuthorizationServerConfig
import wag.server.agent.AgentDirectory
import wag.server.policy.AuthorizationPolicy
import wag.server.registration.{WipKeyResolver, WipRegistrations}
import wag.server.validation.{ReplayGuard, ValidatedWag, WagValidator}

/** A successful token response. There is no refresh token: the AS MUST NOT issue one for this grant (section 5).
  */
final case class TokenResponse(accessToken: AccessToken, expiresIn: Long, scope: Set[ScopeToken]) {
  val tokenType: String = "Bearer"
}

/** Handles `grant_type=urn:ietf:params:oauth:grant-type:jwt-bearer` token requests that carry a WAG (section 5).
  *
  * No client authentication is required and `client_id` has no meaning here: the AS MUST NOT require a client
  * registration per Agent.
  */
final class TokenEndpoint[F[_]: Sync](
    config: AuthorizationServerConfig,
    validator: WagValidator[F],
    policy: AuthorizationPolicy[F],
    tokens: AccessTokenIssuer[F]
) {

  private type Result[A] = EitherT[F, OAuthError, A]

  /** Handles a form body, decoded but not yet checked: see [[TokenRequest.fromForm]]. */
  def handle(form: Map[String, List[String]]): F[Either[OAuthError, TokenResponse]] =
    TokenRequest.fromForm(form).fold(e => e.asLeft[TokenResponse].pure[F], handle)

  def handle(request: TokenRequest): F[Either[OAuthError, TokenResponse]] = {
    val flow: Result[TokenResponse] = for {
      _         <- EitherT.fromEither[F](checkResource(request))
      wag       <- EitherT(validator.validate(request.assertion)).leftMap(OAuthError.fromWag(_, config.errorUri))
      requested <- EitherT.fromEither[F](requestedScope(wag, request.scope))
      access    <- EitherT(policy.decide(wag, request.resource, requested))
        .leftMap(OAuthError.fromPolicy(_, wag.agent, config.errorUri))
      token <- EitherT.liftF(tokens.issue(wag, access))
    } yield TokenResponse(token.value, token.expiresInSeconds, token.scope)
    flow.value
  }

  /** The WIP asserts scopes in the `scope` claim. A `scope` request parameter (RFC 7523 section 2.1) may only narrow
    * them further.
    */
  private def requestedScope(
      wag: ValidatedWag,
      narrowed: Option[Set[ScopeToken]]
  ): Either[OAuthError, Set[ScopeToken]] =
    (wag.claims.scope, narrowed) match {
      case (asserted, None)                        => Right(asserted)
      case (asserted, Some(n)) if asserted.isEmpty => Right(n)
      case (asserted, Some(n))                     =>
        val both = asserted.intersect(n)
        Either.cond(
          both.nonEmpty,
          both,
          OAuthError(OAuthErrorCode.InvalidScope, "requested scope is outside the assertion's scope")
        )
    }

  /** `resource` is RECOMMENDED; the AS MAY refuse a request that lacks it (RFC 8707). */
  private def checkResource(request: TokenRequest): Either[OAuthError, Unit] =
    Either.cond(
      !config.requireResource || request.resource.isDefined,
      (),
      OAuthError(OAuthErrorCode.InvalidTarget, "the resource parameter is required")
    )
}

object TokenEndpoint {

  /** Wires an endpoint with in-memory replay protection and Agent tracking. */
  def inMemory[F[_]: Sync](
      config: AuthorizationServerConfig,
      registrations: WipRegistrations,
      keys: WipKeyResolver[F],
      policy: AuthorizationPolicy[F],
      tokens: AccessTokenIssuer[F]
  ): F[TokenEndpoint[F]] =
    for {
      replay <- ReplayGuard.inMemory[F]
      agents <- AgentDirectory.inMemory[F]
    } yield new TokenEndpoint[F](
      config,
      new WagValidator[F](config, registrations, keys, replay, agents),
      policy,
      tokens
    )
}
