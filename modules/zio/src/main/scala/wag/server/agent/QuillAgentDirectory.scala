package wag.server.agent

import io.getquill.*
import io.getquill.jdbczio.Quill
import java.time.Instant
import zio.{IO, Task, UIO, URLayer, ZIO, ZLayer}

import wag.model.*
import wag.server.postgres.QuillCodecs.given
import wag.server.registration.WipRegistration

/** An [[AgentDirectory]] in PostgreSQL, with Quill, which writes the SQL while compiling. The table is in
  * `wag/postgres/V1__wag.sql`.
  *
  * A new Agent is added under a lock on its registration, so that two instances cannot both add the last one its cap
  * allows. Agents seen before, which is nearly every request, need no lock.
  */
final class QuillAgentDirectory(quill: Quill.Postgres[SnakeCase]) extends AgentDirectory {
  import QuillAgentDirectory.*
  import quill.*

  private inline def agents = quote(querySchema[StoredAgent]("known_agent"))

  def accept(
      reg: WipRegistration,
      agent: AgentId,
      nickname: Option[Nickname],
      now: Instant
  ): IO[AgentLimitReached, AgentRecord] = {
    val key = AgentKey(reg.id, agent)
    quill
      .transaction {
        orElse(update(key, nickname, now)) {
          // Again under the lock: another request may have added this Agent just before.
          lock(reg.id) *> orElse(update(key, nickname, now)) {
            ZIO.whenZIO(hasRoom(reg))(insert(key, nickname, now))
          }
        }
      }
      .orDie
      .someOrFail(AgentLimitReached(reg.id))
      .map(_.toRecord(key))
  }

  def lookup(key: AgentKey): UIO[Option[AgentRecord]] =
    run(quote {
      agents
        .filter(a => a.registrationId == lift(key.registration) && a.agentId == lift(key.agent))
        .map(a => KnownAgentRow(a.firstSeen, a.lastSeen, a.nickname))
    })
      .map(_.headOption)
      .map(_.map(_.toRecord(key)))
      .orDie

  private def orElse[A](first: Task[Option[A]])(second: Task[Option[A]]): Task[Option[A]] =
    first.flatMap(_.fold(second)(found => ZIO.some(found)))

  private def update(key: AgentKey, nickname: Option[Nickname], now: Instant): Task[Option[KnownAgentRow]] =
    run(quote {
      agents
        .filter(a => a.registrationId == lift(key.registration) && a.agentId == lift(key.agent))
        .update(
          _.lastSeen      -> lift(now),
          a => a.nickname -> sql"coalesce(${lift(nickname)}, ${a.nickname})".as[Option[Nickname]]
        )
        .returningMany(a => KnownAgentRow(a.firstSeen, a.lastSeen, a.nickname))
    }).map(_.headOption)

  private def lock(registration: RegistrationId): Task[Unit] =
    run(
      sql"SELECT pg_advisory_xact_lock(hashtextextended(${lift(registration)}, 0))::text AS locked"
        .as[Query[String]]
    ).unit

  private def hasRoom(reg: WipRegistration): Task[Boolean] =
    reg.maxAgents.fold(ZIO.succeed(true)) { limit =>
      run(quote(agents.filter(_.registrationId == lift(reg.id)).size)).map(_ < (limit: Int))
    }

  private def insert(key: AgentKey, nickname: Option[Nickname], now: Instant): Task[KnownAgentRow] = {
    val agent = StoredAgent(key.registration, key.agent, firstSeen = now, lastSeen = now, nickname)
    run(quote(agents.insertValue(lift(agent)))).as(KnownAgentRow(now, now, nickname))
  }
}

object QuillAgentDirectory {
  private final case class StoredAgent(
      registrationId: RegistrationId,
      agentId: AgentId,
      firstSeen: Instant,
      lastSeen: Instant,
      nickname: Option[Nickname]
  )

  val layer: URLayer[Quill.Postgres[SnakeCase], AgentDirectory] = ZLayer.fromFunction(QuillAgentDirectory(_))
}
