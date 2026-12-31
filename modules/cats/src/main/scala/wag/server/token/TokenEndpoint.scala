package wag.server.token

import cats.data.EitherT
import cats.effect.Sync
import cats.syntax.all.*

import wag.server.AuthorizationServerConfig
import wag.server.agent.AgentDirectory
import wag.server.policy.AuthorizationPolicy
import wag.server.registration.{WipKeyResolver, WipRegistrations}
import wag.server.validation.{ReplayGuard, WagError, WagValidator}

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
    def fromWagError(e: WagError): OAuthError = OAuthError.fromWagError(e, config.errorUri, Some(config.retryAfter))
    val flow: Result[TokenResponse]           = for {
      _         <- EitherT.fromEither[F](TokenRequestRules.checkResource(config, request))
      wag       <- EitherT(validator.authenticate(request.assertion)).leftMap(fromWagError)
      requested <- EitherT.fromEither[F](TokenRequestRules.requestedScope(wag.claims, request.scope))
      access    <- EitherT(policy.decide(wag, request.resource, requested))
        .leftMap(OAuthError.fromPolicyDenial(_, wag.agent, config.errorUri))
      // Only an Agent that policy grants something is recorded, and counts towards maxAgents.
      _      <- EitherT(validator.admit(wag)).leftMap(fromWagError)
      issued <- EitherT(tokens.issue(wag, access)).leftMap(fromWagError)
    } yield TokenResponse.from(issued)
    flow.value
  }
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
    } yield TokenEndpoint[F](
      config,
      WagValidator[F](config, registrations, keys, replay, agents),
      policy,
      tokens
    )
}
