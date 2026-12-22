package wag.server.policy

import cats.Applicative
import cats.syntax.all.*

import wag.model.*
import wag.server.validation.ValidatedWag

/** One permission: Agents of a registration whose `claim` holds `value` may get `scopes` for `resource`. Claim names
  * are read per registration: the same claim from another WIP is not assumed to mean the same thing (section 6.2).
  * [[wag.model.PolicyClaimName]] cannot be `nickname`.
  */
final case class PermissionRule(claim: PolicyClaimName, value: String, resource: ResourceUri, scopes: Set[Scope])

/** Maps WAG claims (e.g. `roles`) to permissions, per registration (section 6.2.1). If no scope was specified, the
  * Agent gets every scope its rules allow.
  */
final class ClaimMappingPolicy[F[_]: Applicative](rules: Map[RegistrationId, List[PermissionRule]])
    extends AuthorizationPolicy[F] {

  def decide(
      wag: ValidatedWag,
      resource: Option[ResourceUri],
      requested: Option[Set[Scope]]
  ): F[Either[PolicyDenial, GrantedAccess]] = {
    val held = rules.getOrElse(wag.registration.id, Nil).filter { r =>
      wag.claims.stringValues(r.claim).contains(r.value)
    }
    val decision: Either[PolicyDenial, GrantedAccess] =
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
    decision.pure[F]
  }
}
