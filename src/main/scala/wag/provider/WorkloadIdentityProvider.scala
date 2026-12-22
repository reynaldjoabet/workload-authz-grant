package wag.provider

import cats.effect.{Clock, Sync}
import cats.syntax.all.*
import com.nimbusds.jose.crypto.ECDSASigner
import com.nimbusds.jose.crypto.impl.ECDSA
import com.nimbusds.jose.jwk.{ECKey, JWKSet}
import com.nimbusds.jose.{JOSEObjectType, JWSHeader}
import com.nimbusds.jwt.{JWTClaimsSet, SignedJWT}
import java.time.Instant
import java.util.{Date, UUID}
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*

import wag.Wag
import wag.model.*

/** An extra claim about the Agent, e.g. `roles`. */
type ClaimValue = String | List[String]

/** The Platform side: the Workload Identity Provider that issues WAGs (section 5.1).
  *
  * How an Agent asks for a WAG is out of scope for the draft. This class only issues them; put it behind whatever the
  * Platform uses, e.g. RFC 8693 token exchange with `requested_token_type` = [[Wag.TokenTypeUri]].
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

  private val signer: ECDSASigner = ECDSASigner(signingKey)
  private val header              =
    JWSHeader
      .Builder(ECDSA.resolveAlgorithm(signingKey.getCurve))
      .`type`(JOSEObjectType(Wag.JwtType))
      .keyID(signingKey.getKeyID)
      .build()

  /** The public keys, to publish at the JWK Set URL or `jwks_uri`. */
  def publicJwks: VerificationKeys =
    // The signing key is an EC key, so there is no RSA key to be too short.
    VerificationKeys.assume(JWKSet(signingKey.toPublicJWK))

  /** Issuer metadata for authorization servers that use [[wag.server.registration.KeySource.IssuerMetadata]]. */
  def metadata(jwksUri: HttpsUrl): IssuerMetadata = IssuerMetadata(issuer, jwksUri)

  /** A WAG naming `agent`, for the AS whose issuer id is `audience`.
    *
    * @param notAfter
    *   the latest `exp` allowed. The WAG expires at the earlier of this and `lifetime` from now, so a broker can pass
    *   the `exp` of the WAG it received. Fails if that leaves no time, since `exp` has whole-second precision.
    */
  def issueWag(
      agent: AgentId,
      audience: IssuerId,
      scope: Set[Scope] = Set.empty,
      nickname: Option[Nickname] = None,
      claims: Map[ClaimName, ClaimValue] = Map.empty,
      notAfter: Option[Instant] = None
  ): F[Assertion] = {
    val reserved = Wag.ReservedClaims ++ differentiatingClaim.map(_.name)
    val clash    = claims.keySet.toSet[String].intersect(reserved)
    if (clash.nonEmpty)
      Sync[F].raiseError(IllegalArgumentException(s"claims reuse reserved names: ${clash.mkString(", ")}"))
    else
      Clock[F].realTimeInstant.flatMap { now =>
        val byLifetime = now.plusMillis(lifetime.toMillis)
        val expiresAt  = notAfter.filter(_.isBefore(byLifetime)).getOrElse(byLifetime)
        // JWT times are whole seconds here, so compare what will be written.
        if (notAfter.exists(_.getEpochSecond <= now.getEpochSecond))
          Sync[F].raiseError(IllegalArgumentException(s"notAfter leaves no time for the WAG: $expiresAt"))
        else
          Sync[F].delay {
            val base = JWTClaimsSet
              .Builder()
              .issuer(issuer)
              .subject(agent)
              .audience(audience)
              .issueTime(Date.from(now))
              .expirationTime(Date.from(expiresAt))
              .jwtID(UUID.randomUUID().toString)
            val withScope           = if (scope.isEmpty) base else base.claim("scope", Scope.render(scope))
            val withNick            = nickname.fold(withScope)(n => withScope.claim("nickname", n))
            val withDifferentiating = differentiatingClaim.fold(withNick)(t => withNick.claim(t.name, t.value))
            val all                 = claims.foldLeft(withDifferentiating) { case (b, (name, value)) =>
              value match {
                case s: String                  => b.claim(name, s)
                case l: List[String] @unchecked => b.claim(name, l.asJava)
              }
            }
            val jwt = SignedJWT(header, all.build())
            jwt.sign(signer)
            Assertion.signed(jwt.serialize())
          }
      }
  }
}
