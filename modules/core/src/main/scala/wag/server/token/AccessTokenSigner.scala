package wag.server.token

import com.nimbusds.jose.crypto.ECDSASigner
import com.nimbusds.jose.crypto.impl.ECDSA
import com.nimbusds.jose.jwk.{ECKey, JWKSet}
import com.nimbusds.jose.{JOSEObjectType, JWSHeader}
import com.nimbusds.jwt.{JWTClaimsSet, SignedJWT}
import java.time.Instant
import java.util.{Date, UUID}

import wag.model.Scope
import wag.server.AuthorizationServerConfig
import wag.server.policy.GrantedAccess
import wag.server.validation.ValidatedWag

/** Builds and signs JWT access tokens, for the `JwtAccessTokenIssuer` of each effect library.
  *
  * Lifetime is the smaller of the configured TTL and what is left of the WAG, since the access token SHOULD NOT
  * significantly outlive the assertion (section 5). `sub` is the Agent's (registration, sub) pair so it is unique
  * across WIPs.
  */
private[wag] final class AccessTokenSigner(config: AuthorizationServerConfig, signingKey: ECKey) {

  private val signer = ECDSASigner(signingKey)
  private val header =
    JWSHeader
      .Builder(ECDSA.resolveAlgorithm(signingKey.getCurve))
      .`type`(JOSEObjectType.JWT)
      .keyID(signingKey.getKeyID)
      .build()

  def publicJwks: JWKSet = JWKSet(signingKey.toPublicJWK)

  /** Not pure: it draws a random `jti` and signature nonce, so call it inside an effect. */
  def sign(wag: ValidatedWag, access: GrantedAccess, now: Instant): IssuedAccessToken = {
    val byTtl   = now.plusMillis(config.accessTokenTtl.toMillis)
    val capped  = if (wag.claims.expiresAt.isBefore(byTtl)) wag.claims.expiresAt else byTtl
    val exp     = if (capped.isAfter(now)) capped else now.plusSeconds(1)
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

  private def secondsBetween(from: Instant, to: Instant): Long =
    math.max(1L, (to.toEpochMilli - from.toEpochMilli) / 1000)
}
