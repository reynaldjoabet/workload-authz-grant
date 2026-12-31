package wag.server.token

import zio.{IO, URLayer, ZIO, ZLayer}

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
final class TokenEndpoint(
    config: AuthorizationServerConfig,
    validator: WagValidator,
    policy: AuthorizationPolicy,
    tokens: AccessTokenIssuer
) {

  /** Handles a form body, decoded but not yet checked: see [[wag.server.token.TokenRequest.fromForm]]. */
  def handle(form: Map[String, List[String]]): IO[OAuthError, TokenResponse] =
    ZIO.fromEither(TokenRequest.fromForm(form)).flatMap(handle)

  def handle(request: TokenRequest): IO[OAuthError, TokenResponse] = {
    def fromWagError(e: WagError): OAuthError = OAuthError.fromWagError(e, config.errorUri, Some(config.retryAfter))
    for {
      _         <- ZIO.fromEither(TokenRequestRules.checkResource(config, request))
      wag       <- validator.authenticate(request.assertion).mapError(fromWagError)
      requested <- ZIO.fromEither(TokenRequestRules.requestedScope(wag.claims, request.scope))
      access    <- policy
        .decide(wag, request.resource, requested)
        .mapError(OAuthError.fromPolicyDenial(_, wag.agent, config.errorUri))
      // Only an Agent that policy grants something is recorded, and counts towards maxAgents.
      _      <- validator.admit(wag).mapError(fromWagError)
      issued <- tokens.issue(wag, access).mapError(fromWagError)
    } yield TokenResponse.from(issued)
  }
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
