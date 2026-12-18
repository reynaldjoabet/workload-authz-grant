package wag.server.validation

import wag.model.RegistrationId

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
