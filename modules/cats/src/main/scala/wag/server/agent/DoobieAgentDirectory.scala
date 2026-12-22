package wag.server.agent

import cats.data.OptionT
import cats.effect.MonadCancelThrow
import cats.syntax.all.*
import io.github.iltotore.iron.doobie.given
import java.time.Instant
import org.typelevel.doobie.*
import org.typelevel.doobie.implicits.*
import org.typelevel.doobie.postgres.implicits.*

import wag.model.*
import wag.server.registration.WipRegistration

/** An [[AgentDirectory]] in PostgreSQL, with doobie. The table is in `wag/postgres/V1__wag.sql`.
  *
  * A new Agent is added under a lock on its registration, so that two instances cannot both add the last one its cap
  * allows. Agents seen before, which is nearly every request, need no lock.
  */
final class DoobieAgentDirectory[F[_]: MonadCancelThrow](transactor: Transactor[F]) extends AgentDirectory[F] {

  def accept(
      reg: WipRegistration,
      agent: AgentId,
      nickname: Option[Nickname],
      now: Instant
  ): F[Either[AgentLimitReached, AgentRecord]] = {
    val key = AgentKey(reg.id, agent)
    OptionT(update(key, nickname, now))
      .orElseF(lock(reg.id) *> insert(key, nickname, now, reg.maxAgents))
      .value
      .transact(transactor)
      .map(_.map(_.toRecord(key)).toRight(AgentLimitReached(reg.id)))
  }

  def lookup(key: AgentKey): F[Option[AgentRecord]] =
    sql"""
      SELECT first_seen, last_seen, nickname
      FROM known_agent
      WHERE registration_id = ${key.registration} AND agent_id = ${key.agent}
    """.query[KnownAgentRow].option.transact(transactor).map(_.map(_.toRecord(key)))

  private def update(key: AgentKey, nickname: Option[Nickname], now: Instant): ConnectionIO[Option[KnownAgentRow]] =
    sql"""
      UPDATE known_agent
      SET last_seen = $now, nickname = coalesce($nickname, nickname)
      WHERE registration_id = ${key.registration} AND agent_id = ${key.agent}
      RETURNING first_seen, last_seen, nickname
    """.query[KnownAgentRow].option

  private def lock(registration: RegistrationId): ConnectionIO[Unit] =
    sql"SELECT pg_advisory_xact_lock(hashtextextended($registration, 0))::text".query[String].unique.void

  /** None if the registration has as many Agents as it may have. */
  private def insert(
      key: AgentKey,
      nickname: Option[Nickname],
      now: Instant,
      maxAgents: Option[AgentLimit]
  ): ConnectionIO[Option[KnownAgentRow]] = {
    sql"""
      INSERT INTO known_agent AS known (registration_id, agent_id, first_seen, last_seen, nickname)
      SELECT ${key.registration}, ${key.agent}, $now, $now, $nickname
      WHERE $maxAgents::int IS NULL
        OR (SELECT count(*) FROM known_agent WHERE registration_id = ${key.registration}) < $maxAgents::int
        OR EXISTS (SELECT FROM known_agent WHERE registration_id = ${key.registration} AND agent_id = ${key.agent})
      ON CONFLICT (registration_id, agent_id)
      DO UPDATE SET last_seen = excluded.last_seen, nickname = coalesce(excluded.nickname, known.nickname)
      RETURNING first_seen, last_seen, nickname
    """.query[KnownAgentRow].option
  }
}
