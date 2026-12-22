package wag.server.policy

import cats.Applicative
import cats.syntax.all.*

import wag.model.*
import wag.server.validation.ValidatedWag

/** Maps WAG claims (e.g. `roles`) to permissions, per registration (section 6.2.1). If no scope was specified, the
  * Agent gets every scope its rules allow.
  */
final class ClaimMappingPolicy[F[_]: Applicative](rules: Map[RegistrationId, List[PermissionRule]])
    extends AuthorizationPolicy[F] {

  def decide(
      wag: ValidatedWag,
      resource: Option[ResourceUri],
      requested: Option[Set[Scope]]
  ): F[Either[PolicyDenial, GrantedAccess]] =
    PermissionRule.decide(rules, wag, resource, requested).pure[F]
}
