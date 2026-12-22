package wag.zio.server.agent

import java.time.Instant
import zio.{IO, Ref, UIO, ULayer, ZLayer}

import wag.model.*
import wag.server.agent.{AgentKey, AgentLimitReached, AgentRecord, KnownAgents}
import wag.server.registration.WipRegistration

/** Agents the AS has accepted.
  *
  * Agents are accepted on first assertion, with no registration (section 6.2.1). That lets a Platform grow this state
  * without AS action, so a registration can cap it (section 10).
  *
  * As with [[wag.zio.server.validation.ReplayGuard]], a store that cannot be reached is a defect.
  */
trait AgentDirectory {
  def accept(
      reg: WipRegistration,
      agent: AgentId,
      nickname: Option[Nickname],
      now: Instant
  ): IO[AgentLimitReached, AgentRecord]

  def lookup(key: AgentKey): UIO[Option[AgentRecord]]
}

object AgentDirectory {

  /** In-process store, so one per AS, and it is lost on restart: the agent cap then starts again from zero. */
  val inMemory: ULayer[AgentDirectory] = ZLayer {
    Ref.make(KnownAgents.empty).map { ref =>
      new AgentDirectory {
        def accept(
            reg: WipRegistration,
            agent: AgentId,
            nickname: Option[Nickname],
            now: Instant
        ): IO[AgentLimitReached, AgentRecord] =
          ref.modify(_.accept(reg, agent, nickname, now).swap).absolve

        def lookup(key: AgentKey): UIO[Option[AgentRecord]] = ref.get.map(_.agents.get(key))
      }
    }
  }
}
