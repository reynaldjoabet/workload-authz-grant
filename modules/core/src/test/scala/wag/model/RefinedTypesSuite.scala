package wag.model

import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jwt.JWTClaimsSet
import io.github.iltotore.iron.*
import io.github.iltotore.iron.constraint.all.*
import munit.FunSuite
import scala.concurrent.duration.*

import wag.model.*
class RefinedTypesSuite extends FunSuite {

  test("issuer ids must be https URLs without query or fragment") {
    assert(IssuerId.either("https://acme.agents.platform.example").isRight)
    assert(IssuerId.either("https://platform.example/tenants/acme").isRight)
    assert(IssuerId.either("http://acme.example").isLeft)
    assert(IssuerId.either("https://acme.example?x=1").isLeft)
    assert(IssuerId.either("https://acme.example#f").isLeft)
    assert(IssuerId.either("https://user:pass@acme.example").isLeft)
    assert(IssuerId.either("https://acme.example:0").isLeft)
    assert(IssuerId.either("https://acme.example:99999").isLeft)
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
    assertEquals(Nickname.truncate("a\u0000b\nc").value: String, "abc")
    // A 2-char emoji straddling index 63-64 is not split in half.
    val withEmoji = "a" * 63 + "\uD83E\uDD16"
    assertEquals(Nickname.truncate(withEmoji).value: String, "a" * 63)
    assert(Scope.either("tickets:read").isRight)
    assert(Scope.either("two words").isLeft)
    assert(Scope.either("quote\"").isLeft)
    assert(Scope.parse("a  b c").map(_.size) == Right(3))
    assert(Scope.parse("").isLeft)
    assert(Scope.parse("  ").isLeft)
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
    assert(compileErrors("Scope(\"two words\")").nonEmpty)
  }

  test("URL literals are checked at compile time, by the same rule as at run time") {
    assertEquals(HttpsUrl("https://x.example/jwks?v=1").value: String, "https://x.example/jwks?v=1")
    assert(compileErrors("HttpsUrl(\"http://x.example/jwks\")").contains("Should be an https URL"))
    assert(compileErrors("HttpsUrl(\"https://x.example/#f\")").contains("Should be an https URL"))
    assert(compileErrors("IssuerId(\"https://x.example?q=1\")").contains("no query or fragment"))
    assert(compileErrors("ResourceUri(\"relative/path\")").contains("Should be an absolute URI"))
    assert(compileErrors("val s = \"https://x.example\".trim; HttpsUrl(s)").nonEmpty)
  }

  // The examples in docs/refined-types.md. The library itself only uses RefinedSubtype.
  private val issuer: IssuerId   = IssuerId("https://as.saas.example")
  private val agent: AgentId     = AgentId("agent/7f3d9as3")
  private val account: AccountId = AccountId("account-1")

  test("a RefinedSubtype can be used as a String, a RefinedType needs .value") {
    val issuerText: String  = issuer
    val accountText: String = account.value
    assertEquals(issuerText, "https://as.saas.example")
    assertEquals(accountText, "account-1")
    assert(issuer == "https://as.saas.example")
    assert(issuer.startsWith("https://"))
    assert(compileErrors("val s: String = account").nonEmpty)
    assert(compileErrors("account == \"account-1\"").nonEmpty)
    assert(compileErrors("account.startsWith(\"account\")").nonEmpty)
  }

  test("a refined type accepts neither an unchecked value nor another refined type") {
    val text = "https://as.saas.example"
    assertEquals(text.length, 23)
    assert(compileErrors("val i: IssuerId = text").nonEmpty)
    assert(compileErrors("val u: AccountId = text").nonEmpty)
    assert(compileErrors("val i: IssuerId = agent").nonEmpty)
    assert(compileErrors("val u: HttpsUrl = issuer").nonEmpty)
    assert(compileErrors("val r: ResourceUri = text").nonEmpty)
    assert(compileErrors("val r: ResourceUri = issuer").nonEmpty)
  }

  test("a refined number can be used as an Int, and arithmetic gives a plain Int") {
    val limit: ByteLimit = ByteLimit(16384)
    val plain: Int       = limit
    assertEquals(plain, 16384)
    assert(!("abc".length > limit))
    assert(ByteLimit.either(limit + 1).isRight)
    assert(compileErrors("ByteLimit(0)").nonEmpty)
    assert(compileErrors("val next: ByteLimit = limit + 1").nonEmpty)
    assert(compileErrors("val a: AgentLimit = limit").nonEmpty)
  }

  test("a typed function around a library call refuses the wrong refined type") {
    def wagClaims(issuer: IssuerId, agent: AgentId, audience: IssuerId): JWTClaimsSet =
      JWTClaimsSet.Builder().issuer(issuer).subject(agent).audience(audience).build()

    val claims = wagClaims(issuer = issuer, agent = agent, audience = issuer)
    assertEquals(claims.getSubject, "agent/7f3d9as3")
    assert(compileErrors("wagClaims(issuer, issuer, issuer)").nonEmpty)
  }

  test("an extension on the builder does not stop the library's own method") {
    extension (b: JWTClaimsSet.Builder) {
      def withAgent(agent: AgentId): JWTClaimsSet.Builder = b.subject(agent)
    }
    val builder = JWTClaimsSet.Builder()
    assertEquals(builder.withAgent(agent).build().getSubject, "agent/7f3d9as3")
    assert(compileErrors("builder.withAgent(issuer)").nonEmpty)
    assert(compileErrors("builder.subject(issuer)").isEmpty)
  }

  test("a plain opaque type checks only what is written by hand") {
    assert(Orders.OrderId.either("order-1").isRight)
    assert(Orders.OrderId.either(" ").isLeft)
    assertEquals(Orders.Unchecked("").toString, "") // accepted, although it is empty
    assert(compileErrors("val o: Orders.OrderId = \"order-1\"").nonEmpty)
  }

  test("a rule alone does not make a separate type") {
    type Agent = String :| Not[Blank]
    type Claim = String :| Not[Blank]
    val a: Agent = "agent-1"
    val c: Claim = a // compiles: same rule, same type
    assertEquals(c: String, "agent-1")
    assert(compileErrors("val claim: ClaimName = agent").nonEmpty)
  }

  test("both kinds print as the plain value") {
    assertEquals(s"$issuer $account", "https://as.saas.example account-1")
  }

  test("durations from literals are checked while compiling, others when they are created") {
    assertEquals(PositiveDuration(30, SECONDS): FiniteDuration, 30.seconds)
    assertEquals(PositiveDuration(0, SECONDS): FiniteDuration, Duration.Zero)
    assert(compileErrors("PositiveDuration(-1, SECONDS)").contains("Should not be negative"))
    assert(compileErrors("val n = 30L; PositiveDuration(n, SECONDS)").contains("not a constant"))
    assert(PositiveDuration.either(Duration.Zero).isRight)
    assert(PositiveDuration.either(-(1.milli)).isLeft)
  }

  test("allowed algorithms are at least one, and public-key only") {
    assert(AllowedAlgorithms.either(Set(JWSAlgorithm.ES256)).isRight)
    assert(AllowedAlgorithms.either(Set.empty).isLeft)
    assert(AllowedAlgorithms.either(Set(JWSAlgorithm.ES256, JWSAlgorithm.HS256)).isLeft)
    assertEquals(AllowedAlgorithms.all: Set[JWSAlgorithm], AllowedAlgorithms.Asymmetric)
    assert(AllowedAlgorithms.either(AllowedAlgorithms.Asymmetric).isRight)
  }
}

/** A RefinedType, to compare with the library's types. */
type AccountId = AccountId.T
object AccountId extends RefinedType[String, Not[Blank]] {
  given CanEqual[T, T] = CanEqual.derived
}

/** Plain opaque types, to compare with iron's: one with a hand-written check, one without. */
object Orders {
  opaque type OrderId = String
  object OrderId {
    def either(s: String): Either[String, OrderId] =
      if (s.isBlank) Left("Should not be blank") else Right(s)
  }

  opaque type Unchecked = String
  object Unchecked { def apply(s: String): Unchecked = s }
}
