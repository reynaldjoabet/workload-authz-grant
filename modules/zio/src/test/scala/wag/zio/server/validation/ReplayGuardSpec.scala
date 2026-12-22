package wag.zio.server.validation

import java.time.Instant
import zio.ZIO
import zio.test.{Spec, ZIOSpecDefault, assertTrue}

import wag.model.{JwtId, RegistrationId}

object ReplayGuardSpec extends ZIOSpecDefault {

  private val t0  = Instant.parse("2026-12-21T10:00:00Z")
  private val reg = RegistrationId("acme")
  private val jti = JwtId("j-1")

  private def firstUse(until: Instant, now: Instant, registration: RegistrationId = reg) =
    ZIO.serviceWithZIO[ReplayGuard](_.firstUse(registration, jti, until, now))

  def spec: Spec[Any, Any] = suite("ReplayGuard")(
    test("a jti is accepted once until it expires, then again") {
      for {
        first  <- firstUse(t0.plusSeconds(60), t0)
        replay <- firstUse(t0.plusSeconds(60), t0.plusSeconds(30))
        other  <- firstUse(t0.plusSeconds(60), t0.plusSeconds(30), RegistrationId("other"))
        later  <- firstUse(t0.plusSeconds(200), t0.plusSeconds(61))
      } yield assertTrue(first, !replay, other, later)
    }.provide(ReplayGuard.inMemory),
    test("of many requests at once with one jti, only one is first") {
      ZIO
        .foreachPar(List.fill(100)(()))(_ => firstUse(t0.plusSeconds(60), t0))
        .map(r => assertTrue(r.count(identity) == 1))
    }.provide(ReplayGuard.inMemory),
    test("disabled lets a jti be used again") {
      firstUse(t0.plusSeconds(60), t0).replicateZIO(2).map(r => assertTrue(r.forall(identity)))
    }.provide(ReplayGuard.disabled)
  )
}
