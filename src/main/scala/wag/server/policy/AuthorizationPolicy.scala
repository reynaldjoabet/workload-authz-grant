package wag.server.policy

import wag.model.*
import wag.server.validation.ValidatedWag

/** What the AS decided to grant. */
final case class GrantedAccess(scope: Set[ScopeToken], resource: Option[ResourceUri])

/** The AS's local authorization policy (section 6.2). The draft leaves it to the AS. */
trait AuthorizationPolicy[F[_]] {

  /** @param requested
    *   the scopes asked for, or None if neither the WAG nor the request specified any
    */
  def decide(
      wag: ValidatedWag,
      resource: Option[ResourceUri],
      requested: Option[Set[ScopeToken]]
  ): F[Either[PolicyDenial, GrantedAccess]]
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
