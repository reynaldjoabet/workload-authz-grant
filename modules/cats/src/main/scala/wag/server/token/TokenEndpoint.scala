package wag.server.token

import cats.data.EitherT
import cats.effect.{Ref, Sync}
import cats.syntax.all.*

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
final class TokenEndpoint[F[_]: Sync] private (
    config: AuthorizationServerConfig,
    validator: WagValidator[F],
    policy: AuthorizationPolicy[F],
    tokens: AccessTokenIssuer[F],
    active: Ref[F, Int]
) {

  private type Result[A] = EitherT[F, OAuthError, A]

  /** Handles a form body, decoded but not yet checked: see [[TokenRequest.fromForm]]. */
  def handle(form: Map[String, List[String]]): F[Either[OAuthError, TokenResponse]] =
    TokenRequest.fromForm(form).fold(e => e.asLeft[TokenResponse].pure[F], handle)

  def handle(request: TokenRequest): F[Either[OAuthError, TokenResponse]] = {
    val flow: Result[TokenResponse] = for {
      _        <- EitherT.fromEither[F](TokenRequestRules.checkResource(config, request))
      verified <- EitherT(validator.verifySignature(request.assertion)).leftMap(fromWagError)
      response <- EitherT(limited(grant(request, verified)))
    } yield response
    flow.value
  }

  /** A counter, not a `Semaphore`, which would need `Concurrent`: nothing here ever waits for a place. */
  private def limited(answer: F[Either[OAuthError, TokenResponse]]): F[Either[OAuthError, TokenResponse]] =
    Sync[F].bracket(active.modify(n => if (n < config.maxTokenRequests) (n + 1, true) else (n, false))) {
      case true  => answer
      case false => OAuthError.serverBusy.asLeft[TokenResponse].pure[F]
    }(entered => active.update(_ - 1).whenA(entered))

  private def grant(request: TokenRequest, verified: SignatureVerifiedWag): F[Either[OAuthError, TokenResponse]] = {
    val flow: Result[TokenResponse] = for {
      wag       <- EitherT(validator.acceptClaims(verified)).leftMap(fromWagError)
      requested <- EitherT.fromEither[F](TokenRequestRules.requestedScope(wag.claims, request.scope))
      access    <- EitherT(policy.decide(wag, request.resource, requested))
        .leftMap(OAuthError.fromPolicyDenial(_, wag.agent, config.errorUri))
      // Only an Agent that policy grants something is recorded, and counts towards maxAgents.
      _      <- EitherT(validator.admit(wag)).leftMap(fromWagError)
      issued <- EitherT(tokens.issue(wag, access)).leftMap(fromWagError)
    } yield TokenResponse.from(issued)
    flow.value
  }

  private def fromWagError(e: WagError): OAuthError =
    OAuthError.fromWagError(e, config.errorUri, Some(config.retryAfter))
}

object TokenEndpoint {

  def make[F[_]: Sync](
      config: AuthorizationServerConfig,
      validator: WagValidator[F],
      policy: AuthorizationPolicy[F],
      tokens: AccessTokenIssuer[F]
  ): F[TokenEndpoint[F]] =
    Ref.of[F, Int](0).map(TokenEndpoint[F](config, validator, policy, tokens, _))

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
      validator = WagValidator[F](config, registrations, keys, replay, agents)
      endpoint <- make[F](config, validator, policy, tokens)
    } yield endpoint
}
