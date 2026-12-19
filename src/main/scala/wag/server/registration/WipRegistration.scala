package wag.server.registration

import com.nimbusds.jose.jwk.JWKSet

import wag.model.*

/** Where the AS gets the WIP's verification keys (section 6.1). */
enum KeySource {

  /** A JWK Set entered directly by the administrator. */
  case Jwks(keys: JWKSet)

  /** A JWK Set URL that the AS fetches over HTTPS. */
  case JwksUrl(uri: HttpsUrl)

  /** `jwks_uri` from metadata published under the issuer id (RFC 8414 / OIDC Discovery). */
  case IssuerMetadata
}

object KeySource {
  // Lets `case KeySource.IssuerMetadata` compile under -language:strictEquality.
  given CanEqual[KeySource, KeySource] = CanEqual.derived
}

/** The AS's record of one Workload Identity Provider (section 2, section 6).
  *
  * It is not a client registration: it yields no client_id or credential. `maxAgents` caps how many distinct Agents the
  * AS accepts on first assertion (section 10).
  */
final case class WipRegistration(
    id: RegistrationId,
    issuer: IssuerId,
    keySource: KeySource,
    differentiatingClaim: Option[DifferentiatingClaim] = None,
    maxAgents: Option[AgentLimit] = None
)
