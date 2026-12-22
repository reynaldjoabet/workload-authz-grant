package wag.server.agent

import java.time.Instant

import wag.model.*

/** What the AS knows about an Agent it has seen. `nickname` is for display only. */
final case class AgentRecord(
    key: AgentKey,
    firstSeen: Instant,
    lastSeen: Instant,
    nickname: Option[Nickname]
)

/** The registration's cap on new Agents is reached (section 10). */
final case class AgentLimitReached(registration: RegistrationId)
