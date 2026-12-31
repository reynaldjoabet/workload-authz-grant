package wag.model

import munit.FunSuite

import wag.server.token.{AccessToken, TokenRequest, TokenResponse}
import wag.testkit.Fixtures.*

class CredentialsSuite extends FunSuite {

  private val assertion = valid(Assertion.either("s3cr3t.a.b"))
  private val token     = valid(AccessToken.either("s3cr3t.a.b"))

  test("access tokens must be nonblank printable ASCII and can be opaque") {
    assert(AccessToken.either("").isLeft)
    assert(AccessToken.either("  \t").isLeft)
    assert(AccessToken.either("   ").isLeft)
    assert(AccessToken.either("a\nb").isLeft)
    assert(AccessToken.either("a\u0000b").isLeft)
    assert(AccessToken.either("caf\u00e9").isLeft)
    assert(AccessToken.either("s3cr3t\n").left.exists(!_.contains("s3cr3t")))
    assert(AccessToken.either("opaque-token").isRight)
  }

  test("credential types remain distinct and errors omit the input") {
    assert(!token.equals(assertion))
    assert(Assertion.either("s3cr3t").left.exists(!_.contains("s3cr3t")))
  }

  test("credentials do not print their value, alone or inside other values") {
    List(
      assertion.toString,
      token.toString,
      Some(assertion).toString,
      TokenRequest(assertion).toString,
      TokenResponse(token, 60, Set.empty).toString
    ).foreach(s => assert(!s.contains("s3cr3t"), s))
  }

  test("credentials are not case classes, whose fields test and logging tools print") {
    List[Matchable](assertion, token).foreach(c => assert(!c.isInstanceOf[Product], c))
    assert(!munitPrint(TokenRequest(assertion)).contains("s3cr3t"))
    assert(!munitPrint(TokenResponse(token, 60, Set.empty)).contains("s3cr3t"))
  }

  test("credentials are equal by value") {
    assertEquals(assertion, valid(Assertion.either("s3cr3t.a.b")))
    assertEquals(assertion.hashCode, valid(Assertion.either("s3cr3t.a.b")).hashCode)
    assertNotEquals(assertion, valid(Assertion.either("other.a.b")))
    assertEquals(token, valid(AccessToken.either("s3cr3t.a.b")))
    assertNotEquals(token, valid(AccessToken.either("other.a.b")))
  }
}
