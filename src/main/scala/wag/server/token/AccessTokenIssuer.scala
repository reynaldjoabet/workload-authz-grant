package wag.server.token

import cats.effect.{Clock, Sync}
import cats.syntax.all.*
import com.nimbusds.jose.crypto.ECDSASigner
import com.nimbusds.jose.crypto.impl.ECDSA
import com.nimbusds.jose.jwk.{ECKey, JWKSet}
import com.nimbusds.jose.{JOSEObjectType, JWSHeader}
import com.nimbusds.jwt.{JWTClaimsSet, SignedJWT}
import java.time.Instant
import java.util.{Date, UUID}

import wag.model.*
import wag.server.AuthorizationServerConfig
import wag.server.policy.GrantedAccess
import wag.server.validation.ValidatedWag

/** An access token; [[value]] is the token itself. A bearer credential, so it is a small final class that hides its
  * value, for the reasons given on [[wag.model.Assertion]].
  */
final class AccessToken(val value: String) {
  override def toString: String = "AccessToken([redacted])"

  override def equals(other: Any): Boolean = other match {
    case that: AccessToken => ConstantTimeEquality.areEqual(value, that.value)
    case _                 => false
  }

  override def hashCode: Int = value.hashCode
}

object AccessToken {
  given CanEqual[AccessToken, AccessToken] = CanEqual.derived
}

final case class IssuedAccessToken(token: AccessToken, expiresInSeconds: Long, scope: Set[Scope])

/** Mints the access token. Its format is the AS's business; the draft does not define it. */
trait AccessTokenIssuer[F[_]] {
  def issue(wag: ValidatedWag, access: GrantedAccess): F[IssuedAccessToken]
}

/** Signed JWT access tokens.
  *
  * Lifetime is the smaller of the configured TTL and what is left of the WAG, since the access token SHOULD NOT
  * significantly outlive the assertion (section 5). `sub` is the Agent's (registration, sub) pair so it is unique
  * across WIPs.
  */
final class JwtAccessTokenIssuer[F[_]: Sync](config: AuthorizationServerConfig, signingKey: ECKey)
    extends AccessTokenIssuer[F] {

  private val signer = ECDSASigner(signingKey)
  private val header =
    JWSHeader
      .Builder(ECDSA.resolveAlgorithm(signingKey.getCurve))
      .`type`(JOSEObjectType.JWT)
      .keyID(signingKey.getKeyID)
      .build()

  /** For resource servers that verify the tokens. */
  def publicJwks: JWKSet = JWKSet(signingKey.toPublicJWK)

  def issue(wag: ValidatedWag, access: GrantedAccess): F[IssuedAccessToken] =
    Clock[F].realTimeInstant.flatMap { now =>
      val byTtl  = now.plusMillis(config.accessTokenTtl.toMillis)
      val capped = if (wag.claims.expiresAt.isBefore(byTtl)) wag.claims.expiresAt else byTtl
      val exp    = if (capped.isAfter(now)) capped else now.plusSeconds(1)
      Sync[F].delay {
        val builder = JWTClaimsSet
          .Builder()
          .issuer(config.issuer)
          .subject(wag.agent.toString)
          .claim("wip_iss", wag.claims.issuer)
          .claim("agent_sub", wag.claims.subject)
          .issueTime(Date.from(now))
          .expirationTime(Date.from(exp))
          .jwtID(UUID.randomUUID().toString)
          .claim("scope", Scope.render(access.scope))
        val claims = access.resource.fold(builder)(r => builder.audience(r)).build()
        val jwt    = SignedJWT(header, claims)
        jwt.sign(signer)
        IssuedAccessToken(AccessToken(jwt.serialize()), secondsBetween(now, exp), access.scope)
      }
    }

  private def secondsBetween(from: Instant, to: Instant): Long =
    math.max(1L, (to.toEpochMilli - from.toEpochMilli) / 1000)
}
