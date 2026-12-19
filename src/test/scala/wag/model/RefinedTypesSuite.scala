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
    assert(ScopeToken.parse("").isLeft)
    assert(ScopeToken.parse("  ").isLeft)
    assert(RegistrationId.either("acme").isRight)
    assert(RegistrationId.either("acme/prod").isLeft)
    assert(RegistrationId.either(" ").isLeft)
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

  // The examples in docs/refined-types.md.
  private val issuer: IssuerId = IssuerId.applyUnsafe("https://as.saas.example")
  private val agent: AgentId   = AgentId("agent/7f3d9as3")

  test("a RefinedSubtype can be used as a String, a RefinedType needs .value") {
    val issuerText: String = issuer
    val agentText: String  = agent.value
    assertEquals(issuerText, "https://as.saas.example")
    assertEquals(agentText, "agent/7f3d9as3")
    assert(issuer == "https://as.saas.example")
    assert(issuer.startsWith("https://"))
    assert(compileErrors("val s: String = agent").nonEmpty)
    assert(compileErrors("agent == \"agent/7f3d9as3\"").nonEmpty)
    assert(compileErrors("agent.startsWith(\"agent/\")").nonEmpty)
  }

  test("neither kind accepts an unchecked String or another refined type") {
    val text = "https://as.saas.example"
    assertEquals(text.length, 23)
    assert(compileErrors("val i: IssuerId = text").nonEmpty)
    assert(compileErrors("val a: AgentId = text").nonEmpty)
    assert(compileErrors("val u: HttpsUrl = issuer").nonEmpty)
    assert(compileErrors("val i: IssuerId = agent").nonEmpty)
    // Two subtypes of String are still not each other.
    assert(compileErrors("val a: Assertion = text").nonEmpty)
    assert(compileErrors("val a: Assertion = issuer").nonEmpty)
  }

  test("both kinds print as the plain value") {
    assertEquals(s"$issuer $agent", "https://as.saas.example agent/7f3d9as3")
  }
}
