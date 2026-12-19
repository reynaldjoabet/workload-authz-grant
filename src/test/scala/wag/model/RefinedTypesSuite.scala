package wag.model

import io.github.iltotore.iron.*
import munit.FunSuite

import wag.model.*
class RefinedTypesSuite extends FunSuite {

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
    assert(JwtId.either("").isLeft)
    assert(Assertion.either("aGVhZGVy.Y2xhaW1z.c2ln-_").isRight)
    assert(Assertion.either("aGVhZGVy.Y2xhaW1z.").isLeft) // unsigned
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
}
