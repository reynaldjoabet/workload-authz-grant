package wag.authlete.model

import com.authlete.common.dto.Workload as JWorkload

import wag.model.{AgentId, IssuerId, Nickname}

/** Workload information.
  *
  * This class represents information about the workload associated with an access token issued by Workload
  * Authorization Grant (WAG).
  *
  * @param provider
  *   The issuer identifier of the Workload Identity Provider. This corresponds to the `iss` claim in the Workload
  *   Authorization Grant (WAG) assertion.
  * @param tenant
  *   The tenant identifier. If the Workload Identity Provider registration specifies a claim name to distinguish
  *   providers sharing the same issuer identifier, the claim must be included in the Workload Authorization Grant (WAG)
  *   assertion. This property corresponds to the claim.
  * @param identifier
  *   The workload identifier (also known as the agent identifier in the context of Workload Authorization Grant). This
  *   corresponds to the `sub` claim in the Workload Authorization Grant (WAG) assertion.
  * @param nickname
  *   The human-readable nickname of the workload. This corresponds to the `nickname` claim in the Workload
  *   Authorization Grant (WAG) assertion. For display only: the draft forbids using it for authorization (section 10).
  */
final case class Workload(
    provider: IssuerId,
    tenant: Option[TenantId],
    identifier: AgentId,
    nickname: Option[Nickname]
) derives CanEqual

object Workload {

  /** Authlete's own type, checked. */
  def from(workload: JWorkload): Either[String, Workload] =
    for {
      provider   <- IssuerId.either(Option(workload.getProvider).getOrElse("")).left.map(e => s"workload.provider: $e")
      identifier <- AgentId
        .either(Option(workload.getIdentifier).getOrElse(""))
        .left
        .map(e => s"workload.identifier: $e")
    } yield Workload(
      provider,
      Option(workload.getTenant).flatMap(TenantId.option),
      identifier,
      Option(workload.getNickname).map(Nickname.truncate)
    )
}
