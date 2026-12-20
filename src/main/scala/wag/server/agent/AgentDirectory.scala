package wag.server.agent

import cats.effect.{Ref, Sync}
import cats.syntax.all.*
import java.time.Instant

import wag.model.*
import wag.server.registration.WipRegistration

/** What the AS knows about an Agent it has seen. `nickname` is for display only. */
final case class AgentRecord(
    key: AgentKey,
    firstSeen: Instant,
    lastSeen: Instant,
    nickname: Option[Nickname]
)

/** The registration's cap on new Agents is reached (section 10). */
final case class AgentLimitReached(registration: RegistrationId)

/** Agents the AS has accepted.
  *
  * Agents are accepted on first assertion, with no registration (section 6.2.1). That lets a Platform grow this state
  * without AS action, so a registration can cap it (section 10).
  */
trait AgentDirectory[F[_]] {
  def observe(
      reg: WipRegistration,
      agent: AgentId,
      nickname: Option[Nickname],
      now: Instant
  ): F[Either[AgentLimitReached, AgentRecord]]

  def lookup(key: AgentKey): F[Option[AgentRecord]]
}

object AgentDirectory {

  /** The Agents, and how many each registration has, so the cap is checked without counting. */
  private final case class Known(agents: Map[AgentKey, AgentRecord], counts: Map[RegistrationId, Int])

  /** In-process store, so one per AS, and it is lost on restart: the agent cap then starts again from zero. */
  def inMemory[F[_]: Sync]: F[AgentDirectory[F]] =
    Ref.of[F, Known](Known(Map.empty, Map.empty)).map { ref =>
      new AgentDirectory[F] {
        def observe(
            reg: WipRegistration,
            agent: AgentId,
            nickname: Option[Nickname],
            now: Instant
        ): F[Either[AgentLimitReached, AgentRecord]] =
          ref.modify { known =>
            val key = AgentKey(reg.id, agent)
            known.agents.get(key) match {
              case Some(r) =>
                val updated = r.copy(lastSeen = now, nickname = nickname.orElse(r.nickname))
                (known.copy(agents = known.agents.updated(key, updated)), Right(updated))
              case None =>
                val count = known.counts.getOrElse(reg.id, 0)
                if (reg.maxAgents.exists(limit => count >= limit)) (known, Left(AgentLimitReached(reg.id)))
                else {
                  val r = AgentRecord(key, now, now, nickname)
                  (Known(known.agents.updated(key, r), known.counts.updated(reg.id, count + 1)), Right(r))
                }
            }
          }

        def lookup(key: AgentKey): F[Option[AgentRecord]] = ref.get.map(_.agents.get(key))
      }
    }
}
