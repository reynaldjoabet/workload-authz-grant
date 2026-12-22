package wag.provider

import java.time.Instant

/** Why a WIP could not issue a WAG. The caller asked for something it cannot have. */
enum WagIssuanceError(val message: String) derives CanEqual {

  /** Extra claims named like ones the WAG profile, or this WIP's differentiating claim, already uses. */
  case ReservedClaims(names: Set[String])
      extends WagIssuanceError(s"claims reuse reserved names: ${names.mkString(", ")}")

  /** `notAfter` has been reached, or would be within the same second. */
  case NoTimeLeft(expiresAt: Instant) extends WagIssuanceError(s"notAfter leaves no time for the WAG: $expiresAt")
}
