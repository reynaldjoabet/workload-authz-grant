package wag.testkit

import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import javax.sql.DataSource
import org.postgresql.ds.PGSimpleDataSource
import org.testcontainers.postgresql.PostgreSQLContainer
import org.testcontainers.utility.DockerImageName
import scala.util.Using

import wag.model.{AgentId, RegistrationId}

/** A database with the empty tables of `V1__wag.sql`, on a PostgreSQL that this JVM starts once, in Docker. */
final class TestDatabase private (val name: String) {
  val host: String           = TestDatabase.server.getHost
  val port: Int              = TestDatabase.server.getMappedPort(PostgreSQLContainer.POSTGRESQL_PORT)
  val user: String           = TestDatabase.User
  val password: String       = TestDatabase.Password
  val dataSource: DataSource = TestDatabase.dataSource(name)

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
  private val Password = UUID.randomUUID().toString // Docker opens the port to the local network
  private val Template = "wag"
  private val count    = AtomicInteger()

  // By tag and digest, so that it doesn't change by itself. Nothing proposes updates: do it with the PostgreSQL version.
  private val Image =
    "postgres:19.0-alpine@sha256:6b82e2d3451fb17269ec8993e3aaad8e02f8d729c8c207a0a3cb83a3e938b6b8"

  // Testcontainers removes it when this JVM ends, even if that is a crash.
  private lazy val server: PostgreSQLContainer = {
    val container = PostgreSQLContainer(DockerImageName.parse(Image).asCompatibleSubstituteFor("postgres"))
      .withUsername(User)
      .withDatabaseName(User)
      .withPassword(Password)
    // Without fsync, which only protects against a crash; many tests connect at once.
    container.setCommand("postgres", "-c", "fsync=off", "-c", "max_connections=300")
    container.start()
    container
  }

  private def dataSource(database: String): DataSource = {
    val source = PGSimpleDataSource()
    source.setServerNames(Array(server.getHost))
    source.setPortNumbers(Array(server.getMappedPort(PostgreSQLContainer.POSTGRESQL_PORT)))
    source.setDatabaseName(database)
    source.setUser(User)
    source.setPassword(Password)
    source
  }

  // Copying a finished database is much faster than creating the tables for each test.
  private lazy val template: String = {
    val schema = Using.resource(getClass.getResourceAsStream("/wag/postgres/V1__wag.sql")) { in =>
      String(in.readAllBytes(), StandardCharsets.UTF_8)
    }
    onServer(s"CREATE DATABASE $Template")
    execute(dataSource(Template), schema)
    // A database with a connection can't be copied, so nobody may connect to this one any more.
    onServer(s"ALTER DATABASE $Template WITH ALLOW_CONNECTIONS false")
    Template
  }

  /** Starts the server. The first start on a computer downloads the image, which can take longer than a test may. */
  def start(): Unit = synchronized { val _ = template }

  def create(): TestDatabase = synchronized {
    val name = s"test_${count.incrementAndGet()}"
    onServer(s"CREATE DATABASE $name TEMPLATE $template")
    new TestDatabase(name)
  }

  private def onServer(sql: String): Unit = execute(dataSource(User), sql)

  private def execute(on: DataSource, sql: String): Unit =
    Using.resource(on.getConnection()) { connection =>
      Using.resource(connection.createStatement()) { statement =>
        val _ = statement.execute(sql)
      }
    }
}
