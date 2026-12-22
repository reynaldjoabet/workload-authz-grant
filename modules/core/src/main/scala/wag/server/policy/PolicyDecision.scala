package wag.server.policy

import wag.model.*

/** What the AS decided to grant. */
final case class GrantedAccess(scope: Set[Scope], resource: Option[ResourceUri])

/** Why the AS's policy refused an otherwise valid WAG. */
enum PolicyDenial derives CanEqual {

  /** The Agent holds no permission at all. */
  case NoPermission

  /** The Agent holds permissions, but not for this resource. */
  case ResourceRefused(resource: ResourceUri)

  /** The Agent holds permissions for several resources, and the request named none. */
  case ResourceRequired

  /** None of the requested scopes is allowed. */
  case ScopeRefused(requested: Set[Scope])
}
