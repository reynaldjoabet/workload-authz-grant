package wag.server

import scala.concurrent.duration.*

import wag.model.*

/** Settings of the authorization server side. Each value is checked when it is created, so a bad one fails at start-up.
  *
  * @param issuer
  *   this AS's issuer id: a WAG's `aud` MUST be this value (section 5.1)
  * @param tokenEndpoint
  *   this AS's token endpoint URL, which the AS MAY also accept as `aud`
  * @param clockSkew
  *   how far the AS's clock may be from a WIP's when checking `exp`, `iat` and `nbf`
  * @param maxAssertionLifetime
  *   local hardening, not in the draft: refuse WAGs whose exp - iat exceeds this
  * @param accessTokenTtl
  *   upper bound on access token lifetime; it is also capped at the WAG's `exp`
  * @param requireResource
  *   refuse requests without `resource` (`invalid_target`), which section 5 allows
  * @param errorUri
  *   link for errors an administrator can resolve (section 7)
  * @param retryAfter
  *   the `Retry-After` sent with `temporarily_unavailable` (503) when a WIP's keys cannot be fetched. Keep it at the
  *   `minRefreshInterval` of [[wag.server.registration.WipKeyFetchConfig]]: no new fetch is made before then.
  * @param maxTokenRequests
  *   how many token requests, each with a valid signature, one token endpoint answers at the same time. One more gets
  *   `temporarily_unavailable` (503) at once, and its WAG can be sent again. The default is a starting value, not a
  *   measured one: set it from a load test, with the size of your connection pool in mind.
  */
final case class AuthorizationServerConfig(
    issuer: IssuerId,
    tokenEndpoint: HttpsUrl,
    acceptTokenEndpointAsAudience: Boolean = true,
    clockSkew: PositiveDuration = PositiveDuration(30, SECONDS),
    maxAssertionLifetime: PositiveDuration = PositiveDuration(5, MINUTES),
    allowedAlgorithms: AllowedAlgorithms = AllowedAlgorithms.all,
    accessTokenTtl: PositiveDuration = PositiveDuration(5, MINUTES),
    requireResource: Boolean = false,
    errorUri: Option[HttpsUrl] = None,
    maxAssertionBytes: ByteLimit = ByteLimit(16384),
    retryAfter: PositiveDuration = PositiveDuration(30, SECONDS),
    maxTokenRequests: TokenRequestLimit = TokenRequestLimit(256)
)

object AuthorizationServerConfig {

  /** Public-key algorithms only: an AS never shares a secret with a WIP. */
  val AsymmetricAlgorithms: AllowedAlgorithms = AllowedAlgorithms.all
}
