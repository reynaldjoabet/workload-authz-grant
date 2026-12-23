package wag.server

import cats.effect.{IO, Resource}
import cats.syntax.all.*
import java.time.Instant
import munit.CatsEffectSuite
import org.typelevel.doobie.Transactor
import org.typelevel.otel4s.metrics.MeterProvider
import org.typelevel.otel4s.trace.TracerProvider
import skunk.Session

import wag.model.*
import wag.server.agent.*
import wag.server.registration.WipRegistration
import wag.server.validation.*
import wag.testkit.Fixtures.*
import wag.testkit.TestDatabase

/** What every [[ReplayGuard]] and [[AgentDirectory]] must do, wherever it stores its data. */
abstract class StorageSuite extends CatsEffectSuite {

  /** Both, with nothing stored yet. */
  def storage: Resource[IO, (ReplayGuard[IO], AgentDirectory[IO])]

  private val t0    = Instant.parse("2026-12-21T10:00:00Z")
  private val t1    = t0.plusSeconds(60)
  private val other = acmeRegistration.copy(id = RegistrationId("other"))
  private val jti   = JwtId("j-1")

  private def capped(limit: AgentLimit): WipRegistration = acmeRegistration.copy(maxAgents = Some(limit))
  private def agent(n: Int): AgentId                     = valid(AgentId.either(s"agent/$n"))

  test("a jti is accepted once until it expires, then again") {
    storage.use { (guard, _) =>
      for {
        first   <- guard.firstUse(acme, jti, t1, t0)
        replay  <- guard.firstUse(acme, jti, t1, t0.plusSeconds(30))
        other   <- guard.firstUse(other.id, jti, t1, t0.plusSeconds(30))
        later   <- guard.firstUse(acme, jti, t0.plusSeconds(200), t0.plusSeconds(61))
        replay2 <- guard.firstUse(acme, jti, t0.plusSeconds(200), t0.plusSeconds(62))
      } yield assertEquals(List(first, replay, other, later, replay2), List(true, false, true, true, false))
    }
  }

  test("of many requests at once with one jti, only one is first") {
    storage.use { (guard, _) =>
      List.fill(20)(guard.firstUse(acme, jti, t1, t0)).parSequence.map(r => assertEquals(r.count(identity), 1))
    }
  }

  test("an agent keeps its first use and its nickname, and gets the new last use") {
    storage.use { (_, agents) =>
      for {
        unknown <- agents.lookup(AgentKey(acme, agentId))
        first   <- agents.accept(acmeRegistration, agentId, Some(Nickname("Tickets")), t0)
        second  <- agents.accept(acmeRegistration, agentId, None, t1)
        found   <- agents.lookup(AgentKey(acme, agentId))
        renamed <- agents.accept(acmeRegistration, agentId, Some(Nickname("Bugs")), t1)
      } yield {
        val key = AgentKey(acme, agentId)
        assertEquals(unknown, None)
        assertEquals(first, Right(AgentRecord(key, t0, t0, Some(Nickname("Tickets")))))
        assertEquals(second, Right(AgentRecord(key, t0, t1, Some(Nickname("Tickets")))))
        assertEquals(found, second.toOption)
        assertEquals(renamed, Right(AgentRecord(key, t0, t1, Some(Nickname("Bugs")))))
      }
    }
  }

  test("a full registration refuses new agents, but not the ones it knows, nor those of another registration") {
    storage.use { (_, agents) =>
      for {
        first   <- agents.accept(capped(AgentLimit(1)), agent(1), None, t0)
        second  <- agents.accept(capped(AgentLimit(1)), agent(2), None, t0)
        refused <- agents.lookup(AgentKey(acme, agent(2)))
        again   <- agents.accept(capped(AgentLimit(1)), agent(1), None, t1)
        same    <- agents.accept(other, agent(1), None, t1)
      } yield {
        assert(first.isRight)
        assertEquals(second, Left(AgentLimitReached(acme)))
        assertEquals(refused, None)
        assert(again.isRight)
        assertEquals(same.map(_.firstSeen), Right(t1))
      }
    }
  }

  test("many new agents at once do not get past the limit") {
    storage.use { (_, agents) =>
      List
        .range(0, 20)
        .parTraverse(n => agents.accept(capped(AgentLimit(3)), agent(n), None, t0))
        .map(r => assertEquals(r.count(_.isRight), 3))
    }
  }

  test("many first requests of one agent at once are all accepted, and count once") {
    storage.use { (_, agents) =>
      List
        .fill(20)(agents.accept(capped(AgentLimit(1)), agentId, None, t0))
        .parSequence
        .map(r => assertEquals(r.count(_.isRight), 20))
    }
  }
}

class InMemoryStorageSuite extends StorageSuite {
  def storage: Resource[IO, (ReplayGuard[IO], AgentDirectory[IO])] =
    Resource.eval((ReplayGuard.inMemory[IO], AgentDirectory.inMemory[IO]).tupled)
}

/** On a database of its own for each test. */
abstract class PostgresStorageSuite extends StorageSuite {

  // Before the first test, so that the start does not count towards that test's timeout.
  override def beforeAll(): Unit = TestDatabase.start()

  def storageOn(database: TestDatabase): Resource[IO, (ReplayGuard[IO], AgentDirectory[IO])]

  def storage: Resource[IO, (ReplayGuard[IO], AgentDirectory[IO])] = database.flatMap(storageOn)

  private val database: Resource[IO, TestDatabase] =
    Resource.make(IO.blocking(TestDatabase.create()))(db => IO.blocking(db.drop()))

  test("a stored nickname that breaks its rule fails the request") {
    database.evalTap(db => IO.blocking(db.insertBrokenAgent(acme, agentId))).flatMap(storageOn).use { (_, agents) =>
      agents.lookup(AgentKey(acme, agentId)).attempt.map(found => assert(found.isLeft, found))
    }
  }
}

class DoobieStorageSuite extends PostgresStorageSuite {
  def storageOn(db: TestDatabase): Resource[IO, (ReplayGuard[IO], AgentDirectory[IO])] =
    Resource.eval(IO.executionContext).map { ec =>
      val transactor = Transactor.fromDataSource[IO](db.dataSource, ec)
      (DoobieReplayGuard(transactor), DoobieAgentDirectory(transactor))
    }
}

class SkunkStorageSuite extends PostgresStorageSuite {
  private given TracerProvider[IO] = TracerProvider.noop
  private given MeterProvider[IO]  = MeterProvider.noop

  def storageOn(db: TestDatabase): Resource[IO, (ReplayGuard[IO], AgentDirectory[IO])] =
    Session
      .Builder[IO]
      .withHost(db.host)
      .withPort(db.port)
      .withUserAndPassword(db.user, db.password)
      .withDatabase(db.name)
      .pooled(8)
      .map(sessions => (SkunkReplayGuard(sessions), SkunkAgentDirectory(sessions)))
}
