package wag.server.agent

import java.time.Instant
import munit.FunSuite

import wag.testkit.Fixtures.*

class KnownAgentRowSuite extends FunSuite {

  test("a nickname that breaks its rule is reported, with the agent it belongs to") {
    val row    = KnownAgentRow(Instant.EPOCH, Instant.EPOCH, Some("n" * 10000))
    val result = row.toRecord(AgentKey(acme, agentId))
    assert(result.left.exists(e => e.getMessage.contains("nickname") && e.getMessage.contains(agentId)), result)
  }
}
