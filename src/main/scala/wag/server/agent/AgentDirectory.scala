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

  def inMemory[F[_]: Sync]: F[AgentDirectory[F]] =
    Ref.of[F, Map[AgentKey, AgentRecord]](Map.empty).map { ref =>
      new AgentDirectory[F] {
        def observe(
            reg: WipRegistration,
            agent: AgentId,
            nickname: Option[Nickname],
            now: Instant
        ): F[Either[AgentLimitReached, AgentRecord]] =
          ref.modify { agents =>
            val key = AgentKey(reg.id, agent)
            agents.get(key) match {
              case Some(r) =>
                val updated = r.copy(lastSeen = now, nickname = nickname.orElse(r.nickname))
                (agents.updated(key, updated), Right(updated))
              case None =>
                val count = agents.keysIterator.count(_.registration == reg.id)
                if (reg.maxAgents.exists(limit => count >= limit.value)) (agents, Left(AgentLimitReached(reg.id)))
                else {
                  val r = AgentRecord(key, now, now, nickname)
                  (agents.updated(key, r), Right(r))
                }
            }
          }

        def lookup(key: AgentKey): F[Option[AgentRecord]] = ref.get.map(_.get(key))
      }
    }
}
