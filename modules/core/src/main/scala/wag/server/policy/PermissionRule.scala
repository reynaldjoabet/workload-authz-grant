package wag.server.policy

import wag.model.*
import wag.server.validation.ValidatedWag

/** One permission: Agents of a registration whose `claim` holds `value` may get `scopes` for `resource`. Claim names
  * are read per registration: the same claim from another WIP is not assumed to mean the same thing (section 6.2).
  * [[wag.model.PolicyClaimName]] cannot be `nickname`.
  */
final case class PermissionRule(claim: PolicyClaimName, value: String, resource: ResourceUri, scopes: Set[Scope])

object PermissionRule {

  /** What a registration's rules allow, for the `ClaimMappingPolicy` of each effect library. */
  private[wag] def decide(
      rules: Map[RegistrationId, List[PermissionRule]],
      wag: ValidatedWag,
      resource: Option[ResourceUri],
      requested: Option[Set[Scope]]
  ): Either[PolicyDenial, GrantedAccess] = {
    val held = rules.getOrElse(wag.registration.id, Nil).filter { r =>
      wag.claims.stringValues(r.claim).contains(r.value)
    }
    if (held.isEmpty) Left(PolicyDenial.NoPermission)
    else {
      val resources = held.map(_.resource).distinct
      val target    = resource match {
        case Some(r) => Either.cond(resources.contains(r), r, PolicyDenial.ResourceRefused(r))
        case None    =>
          resources match {
            case only :: Nil => Right(only)
            case _           => Left(PolicyDenial.ResourceRequired)
          }
      }
      target.flatMap { r =>
        val allowed = held.filter(_.resource == r).flatMap(_.scopes).toSet
        // The AS MAY grant a subset of what was asked for.
        val granted = requested.fold(allowed)(_.intersect(allowed))
        Either.cond(
          granted.nonEmpty,
          GrantedAccess(granted, Some(r)),
          PolicyDenial.ScopeRefused(requested.getOrElse(Set.empty))
        )
      }
    }
  }
}
