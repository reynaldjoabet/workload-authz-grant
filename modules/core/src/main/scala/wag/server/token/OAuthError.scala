package wag.server.token

import scala.concurrent.duration.{DurationInt, FiniteDuration}

import wag.Wag
import wag.model.{HttpsUrl, Scope}
import wag.server.agent.AgentKey
import wag.server.policy.PolicyDenial
import wag.server.validation.WagError

/** The error codes this token endpoint returns.
  *
  * @param value
  *   the `error` parameter as it is sent
  */
enum OAuthErrorCode(val value: String) derives CanEqual {
  // RFC 6749 section 5.2
  case InvalidRequest       extends OAuthErrorCode("invalid_request")
  case InvalidGrant         extends OAuthErrorCode("invalid_grant")
  case InvalidScope         extends OAuthErrorCode("invalid_scope")
  case UnsupportedGrantType extends OAuthErrorCode("unsupported_grant_type")
  // RFC 8707 section 2
  case InvalidTarget extends OAuthErrorCode("invalid_target")
  // Defined in RFC 6749 section 4.1.2.1; used here when a WIP's keys cannot be fetched, and when the
  // server is busy
  case TemporarilyUnavailable extends OAuthErrorCode("temporarily_unavailable")
}

/** An OAuth error response from the token endpoint (RFC 6749 section 5.2). */
final case class OAuthError(
    error: OAuthErrorCode,
    description: String,
    uri: Option[HttpsUrl] = None,
    status: Int = 400,
    retryAfter: Option[FiniteDuration] = None
)

object OAuthError {

  // Section 7: error_description SHOULD say who must act.
  private val Admin    = "AS administrator must act: "
  private val Platform = "Platform must act: "

  def invalidRequest(d: String): OAuthError       = OAuthError(OAuthErrorCode.InvalidRequest, d)
  def unsupportedGrantType(d: String): OAuthError = OAuthError(OAuthErrorCode.UnsupportedGrantType, d)

  /** The server answers as many token requests as it may. The assertion was not used up, so it can be sent again. */
  val serverBusy: OAuthError =
    OAuthError(
      OAuthErrorCode.TemporarilyUnavailable,
      "the server is busy, try again later",
      status = 503,
      retryAfter = Some(1.second)
    )

  /** @param retryAfter
    *   sent as `Retry-After` with `temporarily_unavailable`, the one error code a client should retry as it is
    */
  def fromWagError(e: WagError, errorUri: Option[HttpsUrl], retryAfter: Option[FiniteDuration] = None): OAuthError = {
    import WagError.*
    e match {
      case UntrustedIssuer(iss) =>
        OAuthError(OAuthErrorCode.InvalidGrant, s"${Admin}no trusted Workload Identity Provider for $iss", errorUri)
      case AmbiguousRegistration(iss) =>
        OAuthError(OAuthErrorCode.InvalidGrant, s"${Admin}assertion matches several registrations for $iss", errorUri)
      case AgentLimitReached(reg) =>
        OAuthError(OAuthErrorCode.InvalidGrant, s"${Admin}registration $reg accepts no more new Agents", errorUri)
      case KeysUnavailable(_) =>
        // The reason names URLs and network errors of the AS's own fetches. The resolver logs it; the caller, who need
        // not be the Platform, is only told to come back.
        OAuthError(
          OAuthErrorCode.TemporarilyUnavailable,
          "keys of the Workload Identity Provider are unavailable, try again later",
          None,
          503,
          retryAfter
        )
      case Malformed(reason) => OAuthError(OAuthErrorCode.InvalidGrant, s"${Platform}malformed assertion: $reason")
      case WrongType(found)  =>
        OAuthError(
          OAuthErrorCode.InvalidGrant,
          s"${Platform}typ must be ${Wag.JwtType}, got ${found.getOrElse("none")}"
        )
      case DisallowedAlgorithm(a) =>
        OAuthError(OAuthErrorCode.InvalidGrant, s"${Platform}signing algorithm $a not accepted")
      case NoMatchingKey =>
        OAuthError(OAuthErrorCode.InvalidGrant, s"${Platform}no registered key matches the assertion header")
      case BadSignature          => OAuthError(OAuthErrorCode.InvalidGrant, s"${Platform}signature does not verify")
      case InvalidClaims(reason) => OAuthError(OAuthErrorCode.InvalidGrant, s"${Platform}$reason")
      case Expired               => OAuthError(OAuthErrorCode.InvalidGrant, s"${Platform}assertion has expired")
      case Replayed => OAuthError(OAuthErrorCode.InvalidGrant, s"${Platform}assertion jti was already used")
    }
  }

  def fromPolicyDenial(d: PolicyDenial, agent: AgentKey, errorUri: Option[HttpsUrl]): OAuthError =
    d match {
      case PolicyDenial.NoPermission =>
        OAuthError(OAuthErrorCode.InvalidGrant, s"${Admin}Agent $agent holds no permission", errorUri)
      case PolicyDenial.ResourceRefused(r) =>
        OAuthError(OAuthErrorCode.InvalidTarget, s"${Admin}Agent $agent holds no permission for $r", errorUri)
      case PolicyDenial.ResourceRequired =>
        OAuthError(OAuthErrorCode.InvalidTarget, "the resource parameter is required for this Agent", errorUri)
      case PolicyDenial.ScopeRefused(s) =>
        OAuthError(
          OAuthErrorCode.InvalidScope,
          s"${Admin}Agent $agent may not have scope ${Scope.render(s)}",
          errorUri
        )
    }
}
