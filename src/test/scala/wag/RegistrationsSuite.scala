package wag

import io.github.iltotore.iron.*
import munit.FunSuite

import Fixtures.*

class RegistrationsSuite extends FunSuite {

  test("issuer ids must be https URLs without query or fragment") {
    assert(IssuerId.either("https://acme.agents.platform.example").isRight)
    assert(IssuerId.either("https://platform.example/tenants/acme").isRight)
    assert(IssuerId.either("http://acme.example").isLeft)
    assert(IssuerId.either("https://acme.example?x=1").isLeft)
    assert(IssuerId.either("https://acme.example#f").isLeft)
    assert(IssuerId.either("acme").isLeft)
  }

  test("the other refined types reject what the draft and RFCs rule out") {
    assert(AgentId.either("").isLeft)
    assert(AgentId.either("   ").isLeft)
    assert(Nickname.either("x" * 65).isLeft)
    assertEquals((Nickname.truncate("x" * 100).value: String).length, 64)
    assert(ScopeToken.either("tickets:read").isRight)
    assert(ScopeToken.either("two words").isLeft)
    assert(ScopeToken.either("quote\"").isLeft)
    assert(ScopeToken.parse("a  b c").map(_.size) == Right(3))
    assert(ResourceUri.either("https://api.saas.example/").isRight)
    assert(ResourceUri.either("relative/path").isLeft)
    assert(ResourceUri.either("https://api.saas.example/#frag").isLeft)
    assert(HttpsUrl.either("http://x.example/jwks").isLeft)
    assert(AgentLimit.either(0).isLeft)
  }

  test("literals are checked at compile time") {
    assert(compileErrors("AgentLimit(0)").nonEmpty)
    assert(compileErrors("AgentId(\"\")").nonEmpty)
    assert(compileErrors("ScopeToken(\"two words\")").nonEmpty)
  }

  test("one registration per issuer needs no tenant claim") {
    assert(Registrations.of(acmeRegistration).isRight)
  }

  test("a shared issuer without tenant claims could match twice, so it is refused") {
    val twin = acmeRegistration.copy(id = RegistrationId("twin"))
    assert(Registrations.of(acmeRegistration, twin).isLeft)
  }

  test("a shared issuer where only some registrations name a tenant is refused") {
    val tenanted = acmeRegistration.copy(id = RegistrationId("t"), tenant = Some(TenantMatch(ClaimName("tenant"), "a")))
    assert(Registrations.of(acmeRegistration, tenanted).isLeft)
  }

  test("a shared issuer needs one tenant claim name and distinct values") {
    def reg(id: String, claim: String, value: String) =
      acmeRegistration.copy(
        id = RegistrationId.applyUnsafe(id),
        tenant = Some(TenantMatch(ClaimName.applyUnsafe(claim), value))
      )
    assert(Registrations.of(reg("a", "tenant", "a"), reg("b", "tenant", "b")).isRight)
    assert(Registrations.of(reg("a", "tenant", "a"), reg("b", "org", "b")).isLeft)
    assert(Registrations.of(reg("a", "tenant", "a"), reg("b", "tenant", "a")).isLeft)
  }

  test("registration ids must be unique, and a tenant claim cannot be a profile claim") {
    assert(Registrations.of(acmeRegistration, acmeRegistration.copy(issuer = asIssuer)).isLeft)
    assert(Registrations.of(acmeRegistration.copy(tenant = Some(TenantMatch(ClaimName("sub"), "x")))).isLeft)
  }
}
