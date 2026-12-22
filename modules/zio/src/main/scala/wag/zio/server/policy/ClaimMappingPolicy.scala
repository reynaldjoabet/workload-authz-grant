package wag.zio.server.policy

import zio.{IO, ULayer, ZIO, ZLayer}

import wag.model.*
import wag.server.policy.{GrantedAccess, PermissionRule, PolicyDenial}
import wag.server.validation.ValidatedWag

/** Maps WAG claims (e.g. `roles`) to permissions, per registration (section 6.2.1). If no scope was specified, the
  * Agent gets every scope its rules allow.
  */
final class ClaimMappingPolicy(rules: Map[RegistrationId, List[PermissionRule]]) extends AuthorizationPolicy {

  def decide(
      wag: ValidatedWag,
      resource: Option[ResourceUri],
      requested: Option[Set[Scope]]
  ): IO[PolicyDenial, GrantedAccess] =
    ZIO.fromEither(PermissionRule.decide(rules, wag, resource, requested))
}

object ClaimMappingPolicy {
  def layer(rules: Map[RegistrationId, List[PermissionRule]]): ULayer[AuthorizationPolicy] =
    ZLayer.succeed[AuthorizationPolicy](ClaimMappingPolicy(rules))
}
