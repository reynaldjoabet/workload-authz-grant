package wag.server.validation

import java.time.Instant
import munit.FunSuite

import wag.model.{JwtId, RegistrationId}

class UsedJwtIdsSuite extends FunSuite {
  test("clock rollback reschedules cleanup and preserves live replay entries") {
    val now                 = Instant.EPOCH
    val reg                 = RegistrationId("acme")
    val id                  = JwtId("one")
    val end                 = now.plusSeconds(60)
    val (seen, _)           = UsedJwtIds.empty.use(reg, id, end, now.plusSeconds(30))
    val (rolledBack, fresh) = seen.use(reg, id, end, now)
    assert(!fresh)
    assertEquals(rolledBack.nextSweep, now.plusSeconds(1))
  }
}
