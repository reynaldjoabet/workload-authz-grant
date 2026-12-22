package wag.server.agent

import java.time.Instant

import wag.model.*
import wag.server.registration.WipRegistration

/** The Agents accepted so far, for the in-memory `AgentDirectory` of each effect library.
  *
  * @param counts
  *   how many Agents each registration has, so the cap is checked without counting
  */
private[wag] final case class KnownAgents(agents: Map[AgentKey, AgentRecord], counts: Map[RegistrationId, Int]) {

  def accept(
      reg: WipRegistration,
      agent: AgentId,
      nickname: Option[Nickname],
      now: Instant
  ): (KnownAgents, Either[AgentLimitReached, AgentRecord]) = {
    val key = AgentKey(reg.id, agent)
    agents.get(key) match {
      case Some(r) =>
        val updated = r.copy(lastSeen = now, nickname = nickname.orElse(r.nickname))
        (copy(agents = agents.updated(key, updated)), Right(updated))
      case None =>
        val count = counts.getOrElse(reg.id, 0)
        if (reg.maxAgents.exists(limit => count >= limit)) (this, Left(AgentLimitReached(reg.id)))
        else {
          val r = AgentRecord(key, now, now, nickname)
          (KnownAgents(agents.updated(key, r), counts.updated(reg.id, count + 1)), Right(r))
        }
    }
  }
}

private[wag] object KnownAgents {
  val empty: KnownAgents = KnownAgents(Map.empty, Map.empty)
}
