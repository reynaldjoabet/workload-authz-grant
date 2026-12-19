package wag.server.agent

import wag.model.*

/** How the AS identifies an Agent: the matched registration and `sub` together, never `sub` alone (sections 4 and 6.1).
  */
final case class AgentKey(registration: RegistrationId, agent: AgentId) derives CanEqual {
  override def toString: String = s"${registration.value}/${agent.value}"
}
