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
import wag.server.validation.{ValidatedWag, WagError}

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
      // RFC 9068 section 2.1: a JWT access token is typed, so that it cannot be taken for another kind of JWT.
      .`type`(AccessTokenSigner.JwtType)
      .keyID(signingKey.getKeyID)
      .build()

  def publicJwks: JWKSet = JWKSet(signingKey.toPublicJWK)

  /** Not pure: it draws a random `jti` and signature nonce, so call it inside an effect.
    *
    * JWT times are whole seconds, so `exp` is computed in whole seconds too: refuse issuance if the cap leaves no valid
    * interval.
    */
  def sign(wag: ValidatedWag, access: GrantedAccess, now: Instant): Either[WagError, IssuedAccessToken] = {
    val byTtl  = now.plusMillis(config.accessTokenTtl.toMillis)
    val capped = if (wag.claims.expiresAt.isBefore(byTtl)) wag.claims.expiresAt else byTtl
    val iat    = now.getEpochSecond
    val exp    = capped.getEpochSecond
    if (exp <= iat) return Left(WagError.Expired)
    val base = JWTClaimsSet
      .Builder()
      .issuer(config.issuer)
      .subject(wag.agent.toString)
      .claim("wip_iss", wag.claims.issuer)
      .claim("agent_sub", wag.claims.subject)
      .issueTime(Date.from(Instant.ofEpochSecond(iat)))
      .expirationTime(Date.from(Instant.ofEpochSecond(exp)))
      .jwtID(UUID.randomUUID().toString)
    // RFC 6749 section 3.3: a scope names at least one scope-token, so no scope means no claim.
    val builder = if (access.scope.isEmpty) base else base.claim("scope", Scope.render(access.scope))
    val claims  = access.resource.fold(builder)(r => builder.audience(r)).build()
    val jwt     = SignedJWT(header, claims)
    jwt.sign(signer)
    Right(IssuedAccessToken(AccessToken.generated(jwt.serialize()), secondsLeft(now, exp), access.scope))
  }

  /** Whole seconds from `now` to `exp`, rounded down so the client never uses the token after it ends. */
  private def secondsLeft(now: Instant, exp: Long): Long =
    java.time.Duration.between(now, Instant.ofEpochSecond(exp)).getSeconds
}

private[wag] object AccessTokenSigner {

  /** RFC 9068 section 2.1. */
  val JwtType: JOSEObjectType = JOSEObjectType("at+jwt")
}
