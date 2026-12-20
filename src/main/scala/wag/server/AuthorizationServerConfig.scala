package wag.server

import com.nimbusds.jose.JWSAlgorithm
import io.github.iltotore.iron.*
import scala.concurrent.duration.*

import wag.model.*

/** Settings of the authorization server side.
  *
  * @param issuer
  *   this AS's issuer id: a WAG's `aud` MUST be this value (section 5.1)
  * @param tokenEndpoint
  *   this AS's token endpoint URL, which the AS MAY also accept as `aud`
  * @param maxAssertionLifetime
  *   local hardening, not in the draft: refuse WAGs whose exp - iat exceeds this
  * @param accessTokenTtl
  *   upper bound on access token lifetime; it is also capped at the WAG's `exp`
  * @param requireResource
  *   refuse requests without `resource` (`invalid_target`), which section 5 allows
  * @param errorUri
  *   link for errors an administrator can resolve (section 7)
  */
final case class AuthorizationServerConfig(
    issuer: IssuerId,
    tokenEndpoint: HttpsUrl,
    acceptTokenEndpointAsAudience: Boolean = true,
    clockSkew: FiniteDuration = 30.seconds,
    maxAssertionLifetime: FiniteDuration = 5.minutes,
    allowedAlgorithms: Set[JWSAlgorithm] = AuthorizationServerConfig.AsymmetricAlgorithms,
    accessTokenTtl: FiniteDuration = 5.minutes,
    requireResource: Boolean = false,
    errorUri: Option[HttpsUrl] = None,
    maxAssertionBytes: ByteLimit = ByteLimit(16384)
)

object AuthorizationServerConfig {

  /** Public-key algorithms only: an AS never shares a secret with a WIP. */
  val AsymmetricAlgorithms: Set[JWSAlgorithm] = Set(
    JWSAlgorithm.ES256,
    JWSAlgorithm.ES384,
    JWSAlgorithm.ES512,
    JWSAlgorithm.RS256,
    JWSAlgorithm.RS384,
    JWSAlgorithm.RS512,
    JWSAlgorithm.PS256,
    JWSAlgorithm.PS384,
    JWSAlgorithm.PS512
  )
}
