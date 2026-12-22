package wag.zio.server.token

import zio.{IO, URLayer, ZIO, ZLayer}

import wag.server.AuthorizationServerConfig
import wag.server.registration.WipRegistrations
import wag.server.token.{OAuthError, TokenRequest, TokenRequestRules, TokenResponse}
import wag.zio.server.agent.AgentDirectory
import wag.zio.server.policy.AuthorizationPolicy
import wag.zio.server.registration.WipKeyResolver
import wag.zio.server.validation.{ReplayGuard, WagValidator}

/** Handles `grant_type=urn:ietf:params:oauth:grant-type:jwt-bearer` token requests that carry a WAG (section 5).
  *
  * No client authentication is required and `client_id` has no meaning here: the AS MUST NOT require a client
  * registration per Agent.
  */
final class TokenEndpoint(
    config: AuthorizationServerConfig,
    validator: WagValidator,
    policy: AuthorizationPolicy,
    tokens: AccessTokenIssuer
) {

  /** Handles a form body, decoded but not yet checked: see [[wag.server.token.TokenRequest.fromForm]]. */
  def handle(form: Map[String, List[String]]): IO[OAuthError, TokenResponse] =
    ZIO.fromEither(TokenRequest.fromForm(form)).flatMap(handle)

  def handle(request: TokenRequest): IO[OAuthError, TokenResponse] =
    for {
      _   <- ZIO.fromEither(TokenRequestRules.checkResource(config, request))
      wag <- validator
        .validate(request.assertion)
        .mapError(OAuthError.fromWagError(_, config.errorUri, Some(config.retryAfter)))
      requested <- ZIO.fromEither(TokenRequestRules.requestedScope(wag.claims, request.scope))
      access    <- policy
        .decide(wag, request.resource, requested)
        .mapError(OAuthError.fromPolicyDenial(_, wag.agent, config.errorUri))
      issued <- tokens.issue(wag, access)
    } yield TokenResponse.from(issued)
}

object TokenEndpoint {

  val layer: URLayer[
    AuthorizationServerConfig & WagValidator & AuthorizationPolicy & AccessTokenIssuer,
    TokenEndpoint
  ] = ZLayer.derive[TokenEndpoint]

  /** An endpoint with in-memory replay protection and Agent tracking. */
  val inMemory: URLayer[
    AuthorizationServerConfig & WipRegistrations & WipKeyResolver & AuthorizationPolicy & AccessTokenIssuer,
    TokenEndpoint
  ] =
    ZLayer.makeSome[
      AuthorizationServerConfig & WipRegistrations & WipKeyResolver & AuthorizationPolicy & AccessTokenIssuer,
      TokenEndpoint
    ](layer, WagValidator.layer, ReplayGuard.inMemory, AgentDirectory.inMemory)
}
