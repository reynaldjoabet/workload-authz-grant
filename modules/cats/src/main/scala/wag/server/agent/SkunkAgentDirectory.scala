package wag.server.agent

import cats.data.OptionT
import cats.effect.{MonadCancelThrow, Resource}
import cats.syntax.all.*
import io.github.iltotore.iron.skunk.given
import java.time.Instant
import skunk.codec.all.text
import skunk.syntax.all.*
import skunk.{Query, Session}

import wag.model.*
import wag.server.postgres.SkunkCodecs.{given, *}
import wag.server.registration.WipRegistration

/** An [[AgentDirectory]] in PostgreSQL, with skunk. The table is in `wag/postgres/V1__wag.sql`.
  *
  * A new Agent is added under a lock on its registration, so that two instances cannot both add the last one its cap
  * allows. Agents seen before, which is nearly every request, need no lock.
  */
final class SkunkAgentDirectory[F[_]: MonadCancelThrow](sessions: Resource[F, Session[F]]) extends AgentDirectory[F] {
  import SkunkAgentDirectory.*

  def accept(
      reg: WipRegistration,
      agent: AgentId,
      nickname: Option[Nickname],
      now: Instant
  ): F[Either[AgentLimitReached, AgentRecord]] = {
    val key  = AgentKey(reg.id, agent)
    val seen = Seen(reg.id, agent, nickname, now)
    sessions
      .use { session =>
        session.transaction.surround {
          OptionT(session.option(update)(seen))
            .orElseF(session.unique(lock)(reg.id) *> session.option(insert)((seen, reg.maxAgents)))
            .value
        }
      }
      .map(_.map(_.toRecord(key)).toRight(AgentLimitReached(reg.id)))
  }

  def lookup(key: AgentKey): F[Option[AgentRecord]] =
    sessions.use(_.option(find)((key.registration, key.agent))).map(_.map(_.toRecord(key)))
}

object SkunkAgentDirectory {

  /** What an assertion says about an Agent: the parameters of both statements. */
  private final case class Seen(registration: RegistrationId, agent: AgentId, nickname: Option[Nickname], now: Instant)

  private val registrationId = column[RegistrationId]
  private val agentId        = column[AgentId]
  private val nickname       = column[Nickname]
  private val row            = (instant *: instant *: nickname.opt).to[KnownAgentRow]

  private val find: Query[(RegistrationId, AgentId), KnownAgentRow] =
    sql"""
      SELECT first_seen, last_seen, nickname
      FROM known_agent
      WHERE registration_id = $registrationId AND agent_id = $agentId
    """.query(row)

  private val update: Query[Seen, KnownAgentRow] =
    sql"""
      UPDATE known_agent
      SET last_seen = $instant, nickname = coalesce(${nickname.opt}, nickname)
      WHERE registration_id = $registrationId AND agent_id = $agentId
      RETURNING first_seen, last_seen, nickname
    """.query(row).contramap(s => (s.now, s.nickname, s.registration, s.agent))

  private val lock: Query[RegistrationId, String] =
    sql"SELECT pg_advisory_xact_lock(hashtextextended($registrationId, 0))::text".query(text)

  /** No row if the registration has as many Agents as it may have. */
  private val insert: Query[(Seen, Option[AgentLimit]), KnownAgentRow] =
    sql"""
      WITH seen (registration_id, agent_id, nickname, now, max_agents) AS (
        VALUES ($registrationId, $agentId, ${nickname.opt}, $instant, ${column[AgentLimit].opt})
      )
      INSERT INTO known_agent AS known (registration_id, agent_id, first_seen, last_seen, nickname)
      SELECT registration_id, agent_id, now, now, nickname
      FROM seen
      WHERE max_agents IS NULL
        OR (SELECT count(*) FROM known_agent k WHERE k.registration_id = seen.registration_id) < max_agents
        OR EXISTS (SELECT FROM known_agent k WHERE (k.registration_id, k.agent_id) = (seen.registration_id, seen.agent_id))
      ON CONFLICT (registration_id, agent_id)
      DO UPDATE SET last_seen = excluded.last_seen, nickname = coalesce(excluded.nickname, known.nickname)
      RETURNING first_seen, last_seen, nickname
    """.query(row).contramap((s, max) => (s.registration, s.agent, s.nickname, s.now, max))
}
