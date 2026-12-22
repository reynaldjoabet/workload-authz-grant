package wag.server.token

import munit.FunSuite

import wag.Wag
import wag.model.*
import wag.testkit.Fixtures.*
class TokenRequestSuite extends FunSuite {

  test("a form becomes a typed request, and client_id is ignored") {
    val parsed =
      TokenRequest.fromForm(form("a.b.c", "resource" -> apiUrl, "scope" -> "tickets:read", "client_id" -> "x"))
    assert(
      parsed == Right(TokenRequest(valid(Assertion.either("a.b.c")), Some(api), Some(scopes("tickets:read")))),
      parsed.toString
    )
  }

  test("resource and scope are optional") {
    assert(TokenRequest.fromForm(form("a.b.c")) == Right(TokenRequest(valid(Assertion.either("a.b.c")))))
  }

  test("an empty scope parameter counts as omitted, a blank one is malformed") {
    assert(TokenRequest.fromForm(form("a.b.c", "scope" -> "")).exists(_.scope.isEmpty))
    assertEquals(
      TokenRequest.fromForm(form("a.b.c", "scope" -> " ")).left.toOption.map(_.error),
      Some(OAuthErrorCode.InvalidScope)
    )
  }

  test("missing, repeated and malformed parameters are refused") {
    def codeOf(f: Map[String, List[String]]): Option[String] = TokenRequest.fromForm(f).left.toOption.map(_.error.value)
    assertEquals(codeOf(Map("grant_type" -> List(Wag.GrantType))), Some("invalid_request"))
    assertEquals(codeOf(form("a.b.c", "assertion" -> "d.e.f")), Some("invalid_request"))
    assertEquals(codeOf(form("a.b.c").updated("grant_type", List("password"))), Some("unsupported_grant_type"))
    assertEquals(codeOf(form("a.b.c", "resource" -> "relative")), Some("invalid_target"))
    assertEquals(codeOf(form("a.b.c", "scope" -> "bad\"scope")), Some("invalid_scope"))
  }

  test("an assertion that is not a signed JWT is refused, without repeating it") {
    List("not-a-jwt", "a.b", "a.b.", "a.b.c.d", "a.b.c d").foreach { bad =>
      TokenRequest.fromForm(form(bad)) match {
        case Left(e) =>
          assertEquals(e.error.value, "invalid_grant")
          assert(!e.description.contains(bad), e.description)
        case Right(_) => fail(s"accepted $bad")
      }
    }
  }

  test("the assertion is not printed") {
    assert(!TokenRequest(valid(Assertion.either("secret.wag.value"))).toString.contains("secret"))
  }
}
