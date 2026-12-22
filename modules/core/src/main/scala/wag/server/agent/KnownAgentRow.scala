package wag.server.agent

import java.time.Instant

import wag.model.*

/** The columns of `known_agent` that say when an Agent was seen, for the `AgentDirectory` of every database library.
  * Their codecs check the nickname.
  */
private[wag] final case class KnownAgentRow(firstSeen: Instant, lastSeen: Instant, nickname: Option[Nickname]) {
  def toRecord(key: AgentKey): AgentRecord = AgentRecord(key, firstSeen, lastSeen, nickname)
}
