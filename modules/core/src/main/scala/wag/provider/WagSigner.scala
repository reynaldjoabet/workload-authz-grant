package wag.provider

import com.nimbusds.jose.crypto.ECDSASigner
import com.nimbusds.jose.crypto.impl.ECDSA
import com.nimbusds.jose.jwk.{ECKey, JWKSet}
import com.nimbusds.jose.{JOSEObjectType, JWSHeader}
import com.nimbusds.jwt.{JWTClaimsSet, SignedJWT}
import java.time.Instant
import java.util.{Date, UUID}
import scala.concurrent.duration.FiniteDuration
import scala.jdk.CollectionConverters.*

import wag.Wag
import wag.model.*

/** An extra claim about the Agent, e.g. `roles`. */
type ClaimValue = String | List[String]

/** Builds and signs WAGs (section 5.1), for the `WorkloadIdentityProvider` of each effect library. */
private[wag] final class WagSigner(
    issuer: IssuerId,
    signingKey: ECKey,
    lifetime: FiniteDuration,
    differentiatingClaim: Option[DifferentiatingClaim]
) {

  private val signer = ECDSASigner(signingKey)
  private val header =
    JWSHeader
      .Builder(ECDSA.resolveAlgorithm(signingKey.getCurve))
      .`type`(JOSEObjectType(Wag.JwtType))
      .keyID(signingKey.getKeyID)
      .build()

  def publicJwks: VerificationKeys =
    // The signing key is an EC key, so there is no RSA key to be too short.
    VerificationKeys.assume(JWKSet(signingKey.toPublicJWK))

  /** Not pure: it draws a random `jti` and signature nonce, so call it inside an effect. */
  def sign(
      agent: AgentId,
      audience: IssuerId,
      scope: Set[Scope],
      nickname: Option[Nickname],
      claims: Map[ClaimName, ClaimValue],
      notAfter: Option[Instant],
      now: Instant
  ): Either[WagIssuanceError, Assertion] = {
    val reserved   = Wag.ReservedClaims ++ differentiatingClaim.map(_.name)
    val clash      = claims.keySet.toSet[String].intersect(reserved)
    val byLifetime = now.plusMillis(lifetime.toMillis)
    val expiresAt  = notAfter.filter(_.isBefore(byLifetime)).getOrElse(byLifetime)
    if (clash.nonEmpty) Left(WagIssuanceError.ReservedClaims(clash))
    // JWT times are whole seconds here, so compare what will be written: exp must be after iat, or no AS accepts it.
    else if (expiresAt.getEpochSecond <= now.getEpochSecond) Left(WagIssuanceError.NoTimeLeft(expiresAt))
    else {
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
      Right(Assertion.generated(jwt.serialize()))
    }
  }
}
