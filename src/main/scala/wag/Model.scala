package wag

import com.nimbusds.jose.jwk.JWKSet

/** Identifiers fixed by draft-carleton-workload-authz-grant-02. */
object Wag {

  /** JOSE `typ` header value a WAG MUST carry (section 5.1, IANA 11.1). */
  val MediaType: String = "oauth-wag+jwt"

  /** The RFC 7523 grant type the WAG is presented with (section 5). */
  val GrantType: String = "urn:ietf:params:oauth:grant-type:jwt-bearer"

  /** Token type URI, e.g. for RFC 8693 token exchange at the WIP (section 5, IANA 11.2). */
  val TokenTypeUri: String = "urn:ietf:params:oauth:token-type:wag"

  /** Value for `authorization_grant_profiles_supported` in AS metadata (section 8). */
  val GrantProfile: String = "urn:ietf:params:oauth:grant-profile:wag"

  /** Claims that the WAG profile itself defines; extra claims may not reuse these names. */
  val ReservedClaims: Set[String] =
    Set("iss", "sub", "aud", "exp", "iat", "nbf", "jti", "scope", "nickname")
}

/** A claim and value that select one WIP among several sharing an issuer id (section 6.3). */
final case class TenantMatch(claim: ClaimName, value: String) derives CanEqual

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
  * It is not a client registration: it yields no client_id or credential. `maxAgents` caps how
  * many distinct Agents the AS accepts on first assertion (section 10).
  */
final case class WipRegistration(
    id: RegistrationId,
    issuer: IssuerId,
    keys: KeySource,
    tenant: Option[TenantMatch] = None,
    maxAgents: Option[AgentLimit] = None
)

/** How the AS identifies an Agent: the matched registration and `sub` together, never `sub`
  * alone (section 6.2).
  */
final case class AgentKey(registration: RegistrationId, agent: AgentId) derives CanEqual {
  override def toString: String = s"${registration.value}/${agent.value}"
}
