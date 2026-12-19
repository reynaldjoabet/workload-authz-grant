package wag.server.registration

import io.github.iltotore.iron.*
import munit.FunSuite

import wag.Wag
import wag.model.*
import wag.provider.*
import wag.server.*
import wag.server.agent.*
import wag.server.policy.*
import wag.server.registration.*
import wag.server.token.*
import wag.server.validation.*
import wag.testkit.Fixtures.*
class WipRegistrationsSuite extends FunSuite {

  test("one registration per issuer needs no differentiating claim") {
    assert(WipRegistrations.of(acmeRegistration).isRight)
  }

  test("a shared issuer without differentiating claims could match twice, so it is refused") {
    val twin = acmeRegistration.copy(id = RegistrationId("twin"))
    assert(WipRegistrations.of(acmeRegistration, twin).isLeft)
  }

  test("a shared issuer where only some registrations name a tenant is refused") {
    val tenanted = acmeRegistration.copy(
      id = RegistrationId("t"),
      differentiatingClaim = Some(DifferentiatingClaim(ClaimName("tenant"), "a"))
    )
    assert(WipRegistrations.of(acmeRegistration, tenanted).isLeft)
  }

  test("a shared issuer needs one differentiating claim name and distinct values") {
    def reg(id: String, claim: String, value: String) =
      acmeRegistration.copy(
        id = RegistrationId.applyUnsafe(id),
        differentiatingClaim = Some(DifferentiatingClaim(ClaimName.applyUnsafe(claim), value))
      )
    assert(WipRegistrations.of(reg("a", "tenant", "a"), reg("b", "tenant", "b")).isRight)
    assert(WipRegistrations.of(reg("a", "tenant", "a"), reg("b", "org", "b")).isLeft)
    assert(WipRegistrations.of(reg("a", "tenant", "a"), reg("b", "tenant", "a")).isLeft)
  }

  test("registration ids must be unique, and a differentiating claim cannot be a profile claim") {
    assert(WipRegistrations.of(acmeRegistration, acmeRegistration.copy(issuer = asIssuer)).isLeft)
    assert(
      WipRegistrations
        .of(acmeRegistration.copy(differentiatingClaim = Some(DifferentiatingClaim(ClaimName("sub"), "x"))))
        .isLeft
    )
  }
}
