package wag.server.token

import cats.effect.{Clock, Sync}
import cats.syntax.all.*
import com.nimbusds.jose.jwk.{ECKey, JWKSet}

import wag.server.AuthorizationServerConfig
import wag.server.policy.GrantedAccess
import wag.server.validation.{ValidatedWag, WagError}

/** Mints the access token. Its format is the AS's business; the draft does not define it. */
trait AccessTokenIssuer[F[_]] {
  def issue(wag: ValidatedWag, access: GrantedAccess): F[Either[WagError, IssuedAccessToken]]
}

/** Signed JWT access tokens.
  *
  * Lifetime is the smaller of the configured TTL and what is left of the WAG, since the access token SHOULD NOT
  * significantly outlive the assertion (section 5). `sub` is the Agent's (registration, sub) pair so it is unique
  * across WIPs.
  */
final class JwtAccessTokenIssuer[F[_]: Sync](config: AuthorizationServerConfig, signingKey: ECKey)
    extends AccessTokenIssuer[F] {

  private val signer = AccessTokenSigner(config, signingKey)

  /** For resource servers that verify the tokens. */
  def publicJwks: JWKSet = signer.publicJwks

  def issue(wag: ValidatedWag, access: GrantedAccess): F[Either[WagError, IssuedAccessToken]] =
    Clock[F].realTimeInstant.flatMap(now => Sync[F].delay(signer.sign(wag, access, now)))
}
