package wag.provider

import cats.effect.{Clock, Sync}
import cats.syntax.all.*
import com.nimbusds.jose.jwk.ECKey
import java.time.Instant
import scala.concurrent.duration.*

import wag.model.*

/** The Platform side: the Workload Identity Provider that issues WAGs (section 5.1).
  *
  * How an Agent asks for a WAG is out of scope for the draft. This class only issues them; put it behind whatever the
  * Platform uses, e.g. RFC 8693 token exchange with `requested_token_type` = [[wag.Wag.TokenTypeUri]].
  *
  * @param lifetime
  *   how long each WAG lasts. Keep it short: a WAG is meant to be exchanged right away, and some clients refuse more
  *   than 60 seconds
  * @param differentiatingClaim
  *   when several WIPs share one issuer id, the claim that tells them apart (section 6.3)
  */
final class WorkloadIdentityProvider[F[_]: Sync](
    val issuer: IssuerId,
    signingKey: ECKey,
    lifetime: FiniteDuration = 60.seconds,
    differentiatingClaim: Option[DifferentiatingClaim] = None
) {

  private val signer = WagSigner(issuer, signingKey, lifetime, differentiatingClaim)

  /** The public keys, to publish at the JWK Set URL or `jwks_uri`. */
  def publicJwks: VerificationKeys = signer.publicJwks

  /** Issuer metadata for authorization servers that use [[wag.server.registration.KeySource.IssuerMetadata]]. */
  def metadata(jwksUri: HttpsUrl): IssuerMetadata = IssuerMetadata(issuer, jwksUri)

  /** A WAG naming `agent`, for the AS whose issuer id is `audience`.
    *
    * @param notAfter
    *   the latest `exp` allowed. The WAG expires at the earlier of this and `lifetime` from now, so a broker can pass
    *   the `exp` of the WAG it received. Fails if that leaves no time, since `exp` has whole-second precision.
    * @return
    *   the WAG; fails with an `IllegalArgumentException` that carries the message of a [[WagIssuanceError]]
    */
  def issueWag(
      agent: AgentId,
      audience: IssuerId,
      scope: Set[Scope] = Set.empty,
      nickname: Option[Nickname] = None,
      claims: Map[ClaimName, ClaimValue] = Map.empty,
      notAfter: Option[Instant] = None
  ): F[Assertion] =
    Clock[F].realTimeInstant.flatMap { now =>
      Sync[F]
        .delay(signer.sign(agent, audience, scope, nickname, claims, notAfter, now))
        .flatMap(_.leftMap(e => IllegalArgumentException(e.message)).liftTo[F])
    }
}
