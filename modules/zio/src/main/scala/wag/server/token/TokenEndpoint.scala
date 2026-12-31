package wag.server.token

import zio.{IO, Semaphore, UIO, URLayer, ZIO, ZLayer}

import wag.server.AuthorizationServerConfig
import wag.server.agent.AgentDirectory
import wag.server.policy.AuthorizationPolicy
import wag.server.registration.{WipKeyResolver, WipRegistrations}
import wag.server.validation.{ReplayGuard, SignatureVerifiedWag, WagError, WagValidator}

/** Handles `grant_type=urn:ietf:params:oauth:grant-type:jwt-bearer` token requests that carry a WAG (section 5).
  *
  * No client authentication is required and `client_id` has no meaning here: the AS MUST NOT require a client
  * registration per Agent.
  *
  * At most `maxTokenRequests` of the config are answered at the same time. One more is refused at once and does not
  * wait: most answers from a queue come after the client has given up. A request takes its place once its signature is
  * verified, so neither callers without a valid WAG nor a WIP that is slow to give its keys can use up the places. It
  * is refused before its `jti` is used up, so the same WAG can be sent again.
  */
final class TokenEndpoint private (
    config: AuthorizationServerConfig,
    validator: WagValidator,
    policy: AuthorizationPolicy,
    tokens: AccessTokenIssuer,
    places: Semaphore
) {

  /** Handles a form body, decoded but not yet checked: see [[wag.server.token.TokenRequest.fromForm]]. */
  def handle(form: Map[String, List[String]]): IO[OAuthError, TokenResponse] =
    ZIO.fromEither(TokenRequest.fromForm(form)).flatMap(handle)

  def handle(request: TokenRequest): IO[OAuthError, TokenResponse] =
    for {
      _        <- ZIO.fromEither(TokenRequestRules.checkResource(config, request))
      verified <- validator.verifySignature(request.assertion).mapError(fromWagError)
      response <- places.tryWithPermit(grant(request, verified)).someOrFail(OAuthError.serverBusy)
    } yield response

  private def grant(request: TokenRequest, verified: SignatureVerifiedWag): IO[OAuthError, TokenResponse] =
    for {
      wag       <- validator.acceptClaims(verified).mapError(fromWagError)
      requested <- ZIO.fromEither(TokenRequestRules.requestedScope(wag.claims, request.scope))
      access    <- policy
        .decide(wag, request.resource, requested)
        .mapError(OAuthError.fromPolicyDenial(_, wag.agent, config.errorUri))
      // Only an Agent that policy grants something is recorded, and counts towards maxAgents.
      _      <- validator.admit(wag).mapError(fromWagError)
      issued <- tokens.issue(wag, access).mapError(fromWagError)
    } yield TokenResponse.from(issued)

  private def fromWagError(e: WagError): OAuthError =
    OAuthError.fromWagError(e, config.errorUri, Some(config.retryAfter))
}

object TokenEndpoint {

  def make(
      config: AuthorizationServerConfig,
      validator: WagValidator,
      policy: AuthorizationPolicy,
      tokens: AccessTokenIssuer
  ): UIO[TokenEndpoint] =
    Semaphore.make(config.maxTokenRequests.toLong).map(TokenEndpoint(config, validator, policy, tokens, _))

  val layer: URLayer[
    AuthorizationServerConfig & WagValidator & AuthorizationPolicy & AccessTokenIssuer,
    TokenEndpoint
  ] = ZLayer {
    for {
      config    <- ZIO.service[AuthorizationServerConfig]
      validator <- ZIO.service[WagValidator]
      policy    <- ZIO.service[AuthorizationPolicy]
      tokens    <- ZIO.service[AccessTokenIssuer]
      endpoint  <- make(config, validator, policy, tokens)
    } yield endpoint
  }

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
