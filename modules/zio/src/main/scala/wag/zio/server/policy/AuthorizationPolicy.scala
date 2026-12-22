package wag.zio.server.policy

import zio.IO

import wag.model.*
import wag.server.policy.{GrantedAccess, PolicyDenial}
import wag.server.validation.ValidatedWag

/** The AS's local authorization policy (section 6.2). The draft leaves it to the AS. */
trait AuthorizationPolicy {

  /** @param requested
    *   the scopes asked for, or None if neither the WAG nor the request specified any
    */
  def decide(
      wag: ValidatedWag,
      resource: Option[ResourceUri],
      requested: Option[Set[Scope]]
  ): IO[PolicyDenial, GrantedAccess]
}
