package wag.testkit

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicInteger
import javax.sql.DataSource
import scala.util.Using

import wag.model.{AgentId, RegistrationId}

/** A database with the empty tables of `V1__wag.sql`, on a PostgreSQL that this JVM starts once. */
final class TestDatabase private (val name: String) {
  val host: String           = "localhost"
  val port: Int              = TestDatabase.server.getPort
  val user: String           = TestDatabase.User
  val dataSource: DataSource = TestDatabase.server.getDatabase(user, name)

  /** Stores an Agent whose nickname is one character too long. */
  def insertBrokenAgent(registration: RegistrationId, agent: AgentId): Unit =
    TestDatabase.execute(
      dataSource,
      s"INSERT INTO known_agent VALUES ('$registration', '$agent', now(), now(), repeat('n', 65))"
    )

  def drop(): Unit = TestDatabase.onServer(s"DROP DATABASE $name WITH (FORCE)")
}

object TestDatabase {
  private val User     = "postgres"
  private val Template = "wag"
  private val count    = AtomicInteger()

  private lazy val server: EmbeddedPostgres = EmbeddedPostgres.start()

  // Copying a finished database is much faster than creating the tables for each test.
  private lazy val template: String = {
    val schema = Using.resource(getClass.getResourceAsStream("/wag/postgres/V1__wag.sql")) { in =>
      String(in.readAllBytes(), StandardCharsets.UTF_8)
    }
    onServer(s"CREATE DATABASE $Template")
    execute(server.getDatabase(User, Template), schema)
    Template
  }

  /** Starts the server. The first start on a computer unpacks it, which can take longer than a test may. */
  def start(): Unit = synchronized { val _ = template }

  def create(): TestDatabase = synchronized {
    val name = s"test_${count.incrementAndGet()}"
    onServer(s"CREATE DATABASE $name TEMPLATE $template")
    new TestDatabase(name)
  }

  private def onServer(sql: String): Unit = execute(server.getPostgresDatabase, sql)

  private def execute(on: DataSource, sql: String): Unit =
    Using.resource(on.getConnection()) { connection =>
      Using.resource(connection.createStatement()) { statement =>
        val _ = statement.execute(sql)
      }
    }
}
