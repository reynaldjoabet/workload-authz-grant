package wag.server.agent

import io.getquill.*
import io.getquill.jdbczio.Quill
import java.time.Instant
import zio.{IO, Task, UIO, URLayer, ZIO, ZLayer}

import wag.model.*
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
    val key  = AgentKey(reg.id, agent)
    val name = nickname.map(n => n: String)
    quill
      .transaction {
        orElse(update(key, name, now)) {
          // Again under the lock: another request may have added this Agent just before.
          lock(reg.id) *> orElse(update(key, name, now)) {
            ZIO.whenZIO(hasRoom(reg))(insert(key, name, now))
          }
        }
      }
      .orDie
      .someOrFail(AgentLimitReached(reg.id))
      .flatMap(row => ZIO.fromEither(row.toRecord(key)).orDie)
  }

  def lookup(key: AgentKey): UIO[Option[AgentRecord]] =
    run(quote {
      agents
        .filter(a => a.registrationId == lift(key.registration: String) && a.agentId == lift(key.agent: String))
        .map(a => KnownAgentRow(a.firstSeen, a.lastSeen, a.nickname))
    })
      .map(_.headOption)
      .flatMap(row => ZIO.foreach(row)(r => ZIO.fromEither(r.toRecord(key))))
      .orDie

  private def orElse[A](first: Task[Option[A]])(second: Task[Option[A]]): Task[Option[A]] =
    first.flatMap(_.fold(second)(found => ZIO.some(found)))

  private def update(key: AgentKey, nickname: Option[String], now: Instant): Task[Option[KnownAgentRow]] =
    run(quote {
      agents
        .filter(a => a.registrationId == lift(key.registration: String) && a.agentId == lift(key.agent: String))
        .update(
          _.lastSeen      -> lift(now),
          a => a.nickname -> sql"coalesce(${lift(nickname)}, ${a.nickname})".as[Option[String]]
        )
        .returningMany(a => KnownAgentRow(a.firstSeen, a.lastSeen, a.nickname))
    }).map(_.headOption)

  private def lock(registration: RegistrationId): Task[Unit] =
    run(
      sql"SELECT pg_advisory_xact_lock(hashtextextended(${lift(registration: String)}, 0))::text AS locked"
        .as[Query[String]]
    ).unit

  private def hasRoom(reg: WipRegistration): Task[Boolean] =
    reg.maxAgents.fold(ZIO.succeed(true)) { limit =>
      run(quote(agents.filter(_.registrationId == lift(reg.id: String)).size)).map(_ < (limit: Int))
    }

  private def insert(key: AgentKey, nickname: Option[String], now: Instant): Task[KnownAgentRow] = {
    val agent = StoredAgent(key.registration, key.agent, firstSeen = now, lastSeen = now, nickname)
    run(quote(agents.insertValue(lift(agent)))).as(KnownAgentRow(now, now, nickname))
  }
}

object QuillAgentDirectory {
  private final case class StoredAgent(
      registrationId: String,
      agentId: String,
      firstSeen: Instant,
      lastSeen: Instant,
      nickname: Option[String]
  )

  val layer: URLayer[Quill.Postgres[SnakeCase], AgentDirectory] = ZLayer.fromFunction(QuillAgentDirectory(_))
}
