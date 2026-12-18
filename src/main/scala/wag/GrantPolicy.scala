package wag

import cats.Applicative
import cats.syntax.all.*

/** What the AS decided to grant. */
final case class Grant(scope: Set[ScopeToken], resource: Option[ResourceUri])

/** The AS's local authorization policy (section 6.2). The draft leaves it to the AS. */
trait GrantPolicy[F[_]] {

  /** @param requested
    *   the scopes asked for; empty means "whatever the Agent is allowed"
    */
  def decide(
      wag: ValidatedWag,
      resource: Option[ResourceUri],
      requested: Set[ScopeToken]
  ): F[Either[PolicyDenial, Grant]]
}

/** One permission: Agents of a registration whose `claim` holds `value` may get `scopes` for
  * `resource`. Claim names are read per registration: the same claim from another WIP is not
  * assumed to mean the same thing (section 6.2). [[PolicyClaim]] cannot be `nickname`.
  */
final case class PermissionRule(claim: PolicyClaim, value: String, resource: ResourceUri, scopes: Set[ScopeToken])

/** Maps WAG claims (e.g. `roles`) to permissions, per registration (section 6.2.1). */
final class ClaimMappingPolicy[F[_]: Applicative](rules: Map[RegistrationId, List[PermissionRule]])
    extends GrantPolicy[F] {

  def decide(
      wag: ValidatedWag,
      resource: Option[ResourceUri],
      requested: Set[ScopeToken]
  ): F[Either[PolicyDenial, Grant]] = {
    val held = rules.getOrElse(wag.registration.id, Nil).filter { r =>
      wag.claims.stringValues(r.claim).contains(r.value)
    }
    val decision: Either[PolicyDenial, Grant] =
      if (held.isEmpty) Left(PolicyDenial.NoPermission)
      else {
        val resources = held.map(_.resource).distinct
        val target = resource match {
          case Some(r) => Either.cond(resources.contains(r), r, PolicyDenial.ResourceRefused(r))
          case None =>
            resources match {
              case only :: Nil => Right(only)
              case _           => Left(PolicyDenial.ResourceRequired)
            }
        }
        target.flatMap { r =>
          val allowed = held.filter(_.resource == r).flatMap(_.scopes).toSet
          // The AS MAY grant a subset of what was asked for.
          val granted = if (requested.isEmpty) allowed else requested.intersect(allowed)
          Either.cond(granted.nonEmpty, Grant(granted, Some(r)), PolicyDenial.ScopeRefused(requested))
        }
      }
    decision.pure[F]
  }
}
