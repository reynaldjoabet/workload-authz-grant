package wag.zio.server.token

import com.nimbusds.jose.jwk.{ECKey, JWKSet}
import zio.{Clock, UIO, URLayer, ZIO, ZLayer}

import wag.server.AuthorizationServerConfig
import wag.server.policy.GrantedAccess
import wag.server.token.{AccessTokenSigner, IssuedAccessToken}
import wag.server.validation.ValidatedWag

/** Mints the access token. Its format is the AS's business; the draft does not define it. */
trait AccessTokenIssuer {
  def issue(wag: ValidatedWag, access: GrantedAccess): UIO[IssuedAccessToken]
}

/** Signed JWT access tokens.
  *
  * Lifetime is the smaller of the configured TTL and what is left of the WAG, since the access token SHOULD NOT
  * significantly outlive the assertion (section 5). `sub` is the Agent's (registration, sub) pair so it is unique
  * across WIPs.
  */
final class JwtAccessTokenIssuer(config: AuthorizationServerConfig, signingKey: ECKey) extends AccessTokenIssuer {

  private val signer = AccessTokenSigner(config, signingKey)

  /** For resource servers that verify the tokens. */
  def publicJwks: JWKSet = signer.publicJwks

  def issue(wag: ValidatedWag, access: GrantedAccess): UIO[IssuedAccessToken] =
    Clock.instant.flatMap(now => ZIO.succeed(signer.sign(wag, access, now)))
}

object JwtAccessTokenIssuer {
  def layer(signingKey: ECKey): URLayer[AuthorizationServerConfig, JwtAccessTokenIssuer] =
    ZLayer.fromFunction((config: AuthorizationServerConfig) => JwtAccessTokenIssuer(config, signingKey))
}
