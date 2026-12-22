package wag.server.agent

import com.augustnagro.magnum.magzio.TransactorZIO
import com.augustnagro.magnum.{DbCodec, DbTx, sql}
import java.time.Instant
import zio.{IO, UIO, URLayer, ZLayer}

import wag.model.*
import wag.server.postgres.MagnumCodecs.given
import wag.server.registration.WipRegistration

/** An [[AgentDirectory]] in PostgreSQL, with Magnum. The table is in `wag/postgres/V1__wag.sql`.
  *
  * A new Agent is added under a lock on its registration, so that two instances cannot both add the last one its cap
  * allows. Agents seen before, which is nearly every request, need no lock.
  */
final class MagnumAgentDirectory(transactor: TransactorZIO) extends AgentDirectory {
  import MagnumAgentDirectory.given

  def accept(
      reg: WipRegistration,
      agent: AgentId,
      nickname: Option[Nickname],
      now: Instant
  ): IO[AgentLimitReached, AgentRecord] = {
    val key = AgentKey(reg.id, agent)
    transactor
      .transact {
        update(key, nickname, now).orElse {
          lock(reg.id)
          insert(key, nickname, now, reg.maxAgents)
        }
      }
      .orDie
      .someOrFail(AgentLimitReached(reg.id))
      .map(_.toRecord(key))
  }

  def lookup(key: AgentKey): UIO[Option[AgentRecord]] =
    transactor
      .connect {
        sql"""
          SELECT first_seen, last_seen, nickname
          FROM known_agent
          WHERE registration_id = ${key.registration} AND agent_id = ${key.agent}
        """.query[KnownAgentRow].run().headOption
      }
      .map(_.map(_.toRecord(key)))
      .orDie

  private def update(key: AgentKey, nickname: Option[Nickname], now: Instant)(using DbTx): Option[KnownAgentRow] =
    sql"""
      UPDATE known_agent
      SET last_seen = $now, nickname = coalesce($nickname, nickname)
      WHERE registration_id = ${key.registration} AND agent_id = ${key.agent}
      RETURNING first_seen, last_seen, nickname
    """.returning[KnownAgentRow].run().headOption

  private def lock(registration: RegistrationId)(using DbTx): Unit = {
    val _ = sql"SELECT pg_advisory_xact_lock(hashtextextended($registration, 0))::text".query[String].run()
  }

  /** None if the registration has as many Agents as it may have. */
  private def insert(key: AgentKey, nickname: Option[Nickname], now: Instant, maxAgents: Option[AgentLimit])(using
      DbTx
  ): Option[KnownAgentRow] = {
    sql"""
      INSERT INTO known_agent AS known (registration_id, agent_id, first_seen, last_seen, nickname)
      SELECT ${key.registration}, ${key.agent}, $now, $now, $nickname
      WHERE $maxAgents::int IS NULL
        OR (SELECT count(*) FROM known_agent WHERE registration_id = ${key.registration}) < $maxAgents::int
        OR EXISTS (SELECT FROM known_agent WHERE registration_id = ${key.registration} AND agent_id = ${key.agent})
      ON CONFLICT (registration_id, agent_id)
      DO UPDATE SET last_seen = excluded.last_seen, nickname = coalesce(excluded.nickname, known.nickname)
      RETURNING first_seen, last_seen, nickname
    """.returning[KnownAgentRow].run().headOption
  }
}

object MagnumAgentDirectory {
  private given DbCodec[KnownAgentRow] = DbCodec.derived

  val layer: URLayer[TransactorZIO, AgentDirectory] = ZLayer.fromFunction(MagnumAgentDirectory(_))
}
