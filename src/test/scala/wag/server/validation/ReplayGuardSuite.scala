package wag.server.validation

import cats.effect.IO
import java.time.Instant
import munit.CatsEffectSuite

import wag.model.{JwtId, RegistrationId}

class ReplayGuardSuite extends CatsEffectSuite {

  private val t0  = Instant.parse("2026-12-21T10:00:00Z")
  private val reg = RegistrationId("acme")
  private val jti = JwtId("j-1")

  test("a jti is accepted once until it expires, then again") {
    for {
      guard  <- ReplayGuard.inMemory[IO]
      first  <- guard.firstUse(reg, jti, t0.plusSeconds(60), t0)
      replay <- guard.firstUse(reg, jti, t0.plusSeconds(60), t0.plusSeconds(30))
      other  <- guard.firstUse(RegistrationId("other"), jti, t0.plusSeconds(60), t0.plusSeconds(30))
      later  <- guard.firstUse(reg, jti, t0.plusSeconds(200), t0.plusSeconds(61))
    } yield assertEquals(List(first, replay, other, later), List(true, false, true, true))
  }

  test("an entry that expired before the next sweep does not count") {
    for {
      guard <- ReplayGuard.inMemory[IO]
      _     <- guard.firstUse(reg, jti, t0.plusMillis(200), t0)
      // Less than a second after the last sweep, so the entry is still stored.
      again <- guard.firstUse(reg, jti, t0.plusSeconds(60), t0.plusMillis(500))
    } yield assert(again)
  }
}
