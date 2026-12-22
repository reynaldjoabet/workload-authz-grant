package wag.server

import com.augustnagro.magnum.magzio.TransactorZIO
import io.getquill.SnakeCase
import io.getquill.jdbczio.Quill
import java.time.Instant
import javax.sql.DataSource
import zio.test.{Spec, ZIOSpecDefault, assertTrue}
import zio.{ULayer, URLayer, ZIO, ZLayer}

import wag.model.*
import wag.server.agent.*
import wag.server.registration.WipRegistration
import wag.server.validation.*
import wag.testkit.Fixtures.*
import wag.testkit.TestDatabase

/** What every [[ReplayGuard]] and [[AgentDirectory]] must do, wherever it stores its data. */
abstract class StorageSpec(name: String) extends ZIOSpecDefault {

  /** Both, with nothing stored yet. Each test builds its own. */
  def storage: ULayer[ReplayGuard & AgentDirectory]

  given CanEqual[AgentRecord, AgentRecord]             = CanEqual.derived
  given CanEqual[AgentLimitReached, AgentLimitReached] = CanEqual.derived

  private val t0    = Instant.parse("2026-12-21T10:00:00Z")
  private val t1    = t0.plusSeconds(60)
  private val other = acmeRegistration.copy(id = RegistrationId("other"))
  private val jti   = JwtId("j-1")

  private def capped(limit: AgentLimit): WipRegistration = acmeRegistration.copy(maxAgents = Some(limit))
  private def agent(n: Int): AgentId                     = valid(AgentId.either(s"agent/$n"))

  private def firstUse(until: Instant, now: Instant, registration: RegistrationId = acme) =
    ZIO.serviceWithZIO[ReplayGuard](_.firstUse(registration, jti, until, now))
  private def accept(reg: WipRegistration, agent: AgentId, nickname: Option[Nickname], now: Instant) =
    ZIO.serviceWithZIO[AgentDirectory](_.accept(reg, agent, nickname, now).either)
  private def lookup(agent: AgentId) =
    ZIO.serviceWithZIO[AgentDirectory](_.lookup(AgentKey(acme, agent)))

  def spec: Spec[Any, Any] = suite(name)(
    test("a jti is accepted once until it expires, then again") {
      for {
        first   <- firstUse(t1, t0)
        replay  <- firstUse(t1, t0.plusSeconds(30))
        other   <- firstUse(t1, t0.plusSeconds(30), other.id)
        later   <- firstUse(t0.plusSeconds(200), t0.plusSeconds(61))
        replay2 <- firstUse(t0.plusSeconds(200), t0.plusSeconds(62))
      } yield assertTrue(first, !replay, other, later, !replay2)
    }.provide(storage),
    test("of many requests at once with one jti, only one is first") {
      ZIO.foreachPar(List.fill(20)(()))(_ => firstUse(t1, t0)).map(r => assertTrue(r.count(identity) == 1))
    }.provide(storage),
    test("an agent keeps its first use and its nickname, and gets the new last use") {
      val key = AgentKey(acme, agentId)
      for {
        unknown <- lookup(agentId)
        first   <- accept(acmeRegistration, agentId, Some(Nickname("Tickets")), t0)
        second  <- accept(acmeRegistration, agentId, None, t1)
        found   <- lookup(agentId)
        renamed <- accept(acmeRegistration, agentId, Some(Nickname("Bugs")), t1)
      } yield assertTrue(
        unknown.isEmpty,
        first == Right(AgentRecord(key, t0, t0, Some(Nickname("Tickets")))),
        second == Right(AgentRecord(key, t0, t1, Some(Nickname("Tickets")))),
        found == second.toOption,
        renamed == Right(AgentRecord(key, t0, t1, Some(Nickname("Bugs"))))
      )
    }.provide(storage),
    test("a full registration refuses new agents, but not the ones it knows, nor those of another registration") {
      for {
        first   <- accept(capped(AgentLimit(1)), agent(1), None, t0)
        second  <- accept(capped(AgentLimit(1)), agent(2), None, t0)
        refused <- lookup(agent(2))
        again   <- accept(capped(AgentLimit(1)), agent(1), None, t1)
        same    <- accept(other, agent(1), None, t1)
      } yield assertTrue(
        first.isRight,
        second == Left(AgentLimitReached(acme)),
        refused.isEmpty,
        again.isRight,
        same.exists(_.firstSeen.equals(t1))
      )
    }.provide(storage),
    test("many new agents at once do not get past the limit") {
      ZIO
        .foreachPar(List.range(0, 20))(n => accept(capped(AgentLimit(3)), agent(n), None, t0))
        .map(r => assertTrue(r.count(_.isRight) == 3))
    }.provide(storage),
    test("many first requests of one agent at once are all accepted, and count once") {
      ZIO
        .foreachPar(List.fill(20)(()))(_ => accept(capped(AgentLimit(1)), agentId, None, t0))
        .map(r => assertTrue(r.count(_.isRight) == 20))
    }.provide(storage)
  )
}

object InMemoryStorageSpec extends StorageSpec("in memory") {
  def storage: ULayer[ReplayGuard & AgentDirectory] = ReplayGuard.inMemory ++ AgentDirectory.inMemory
}

/** On a database of its own for each test. */
abstract class PostgresStorageSpec(name: String) extends StorageSpec(name) {
  def storageOn: URLayer[DataSource, ReplayGuard & AgentDirectory]

  def storage: ULayer[ReplayGuard & AgentDirectory] = database(_ => ()) >>> storageOn

  private def database(prepare: TestDatabase => Unit): ULayer[DataSource] =
    ZLayer.scoped {
      ZIO
        .acquireRelease(ZIO.attemptBlocking(TestDatabase.create()))(db => ZIO.attemptBlocking(db.drop()).orDie)
        .tap(db => ZIO.attemptBlocking(prepare(db)))
        .map(_.dataSource)
        .orDie
    }

  override def spec: Spec[Any, Any] =
    super.spec + test(s"$name: a stored nickname that breaks its rule fails the request") {
      ZIO.serviceWithZIO[AgentDirectory](_.lookup(AgentKey(acme, agentId))).sandbox.either.map { found =>
        val refused = found.left.exists(_.defects.exists(_.getMessage.contains("Should have a maximum length of 64")))
        assertTrue(refused)
      }
    }.provide(database(_.insertBrokenAgent(acme, agentId)) >>> storageOn)
}

object MagnumStorageSpec extends PostgresStorageSpec("Magnum") {
  def storageOn: URLayer[DataSource, ReplayGuard & AgentDirectory] =
    TransactorZIO.layer >>> (MagnumReplayGuard.layer ++ MagnumAgentDirectory.layer)
}

object QuillStorageSpec extends PostgresStorageSpec("Quill") {
  def storageOn: URLayer[DataSource, ReplayGuard & AgentDirectory] =
    Quill.Postgres.fromNamingStrategy(SnakeCase) >>> (QuillReplayGuard.layer ++ QuillAgentDirectory.layer)
}
