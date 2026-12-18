package wag

/** Why a WAG was rejected. Each case says who has to act to fix it (section 7). */
enum WagError derives CanEqual {
  case Malformed(reason: String)
  case UntrustedIssuer(issuer: String)
  case AmbiguousRegistration(issuer: String)
  case WrongType(found: Option[String])
  case DisallowedAlgorithm(alg: String)
  case NoMatchingKey
  case BadSignature
  case KeysUnavailable(reason: String)
  case InvalidClaims(reason: String)
  case Expired
  case Replayed
  case AgentLimitReached(registration: RegistrationId)
}

/** Why the AS's policy refused an otherwise valid WAG. */
enum PolicyDenial derives CanEqual {

  /** The Agent holds no permission at all. */
  case NoPermission

  /** The Agent holds permissions, but not for this resource. */
  case ResourceRefused(resource: ResourceUri)

  /** The Agent holds permissions for several resources, and the request named none. */
  case ResourceRequired

  /** None of the requested scopes is allowed. */
  case ScopeRefused(requested: Set[ScopeToken])
}

/** An OAuth error response from the token endpoint (RFC 6749 section 5.2). */
final case class OAuthError(
    error: String,
    description: String,
    uri: Option[String] = None,
    status: Int = 400
)

object OAuthError {

  // Section 7: error_description SHOULD say who must act.
  private val Admin    = "AS administrator must act: "
  private val Platform = "Platform must act: "

  def invalidRequest(d: String): OAuthError       = OAuthError("invalid_request", d)
  def unsupportedGrantType(d: String): OAuthError = OAuthError("unsupported_grant_type", d)

  def fromWag(e: WagError, errorUri: Option[String]): OAuthError = {
    import WagError.*
    e match {
      case UntrustedIssuer(iss) =>
        OAuthError("invalid_grant", s"${Admin}no trusted Workload Identity Provider for $iss", errorUri)
      case AmbiguousRegistration(iss) =>
        OAuthError("invalid_grant", s"${Admin}assertion matches several registrations for $iss", errorUri)
      case AgentLimitReached(reg) =>
        OAuthError("invalid_grant", s"${Admin}registration $reg accepts no more new Agents", errorUri)
      case KeysUnavailable(reason) =>
        OAuthError("temporarily_unavailable", s"keys of the Workload Identity Provider unavailable: $reason", None, 503)
      case Malformed(reason)       => OAuthError("invalid_grant", s"${Platform}malformed assertion: $reason")
      case WrongType(found)        => OAuthError("invalid_grant", s"${Platform}typ must be ${Wag.MediaType}, got ${found.getOrElse("none")}")
      case DisallowedAlgorithm(a)  => OAuthError("invalid_grant", s"${Platform}signing algorithm $a not accepted")
      case NoMatchingKey           => OAuthError("invalid_grant", s"${Platform}no registered key matches the assertion header")
      case BadSignature            => OAuthError("invalid_grant", s"${Platform}signature does not verify")
      case InvalidClaims(reason)   => OAuthError("invalid_grant", s"${Platform}$reason")
      case Expired                 => OAuthError("invalid_grant", s"${Platform}assertion has expired")
      case Replayed                => OAuthError("invalid_grant", s"${Platform}assertion jti was already used")
    }
  }

  def fromPolicy(d: PolicyDenial, agent: AgentKey, errorUri: Option[String]): OAuthError =
    d match {
      case PolicyDenial.NoPermission =>
        OAuthError("invalid_grant", s"${Admin}Agent $agent holds no permission", errorUri)
      case PolicyDenial.ResourceRefused(r) =>
        OAuthError("invalid_target", s"${Admin}Agent $agent holds no permission for $r", errorUri)
      case PolicyDenial.ResourceRequired =>
        OAuthError("invalid_target", "the resource parameter is required for this Agent", errorUri)
      case PolicyDenial.ScopeRefused(s) =>
        OAuthError("invalid_scope", s"${Admin}Agent $agent may not have scope ${ScopeToken.render(s)}", errorUri)
    }
}
