package wag.server.agent

import cats.effect.{Ref, Sync}
import cats.syntax.all.*
import java.time.Instant

import wag.model.*
import wag.server.registration.WipRegistration

/** Agents the AS has accepted.
  *
  * Agents are accepted on first assertion, with no registration (section 6.2.1). That lets a Platform grow this state
  * without AS action, so a registration can cap it (section 10).
  */
trait AgentDirectory[F[_]] {
  def accept(
      reg: WipRegistration,
      agent: AgentId,
      nickname: Option[Nickname],
      now: Instant
  ): F[Either[AgentLimitReached, AgentRecord]]

  def lookup(key: AgentKey): F[Option[AgentRecord]]
}

object AgentDirectory {

  /** In-process store, so one per AS, and it is lost on restart: the agent cap then starts again from zero. */
  def inMemory[F[_]: Sync]: F[AgentDirectory[F]] =
    Ref.of[F, KnownAgents](KnownAgents.empty).map { ref =>
      new AgentDirectory[F] {
        def accept(
            reg: WipRegistration,
            agent: AgentId,
            nickname: Option[Nickname],
            now: Instant
        ): F[Either[AgentLimitReached, AgentRecord]] =
          ref.modify(_.accept(reg, agent, nickname, now))

        def lookup(key: AgentKey): F[Option[AgentRecord]] = ref.get.map(_.agents.get(key))
      }
    }
}
