package wag.model

import java.time.LocalDate
import java.util.UUID
import munit.FunSuite
import scala.concurrent.duration.*

/** The types of package.scala. */
class IdentityTypesSuite extends FunSuite {

  private type Check = String => Either[String, Any]

  private def rule(name: String, checks: Check*)(accepted: String*)(refused: String*): Unit =
    test(s"$name: accepts what its rule allows and refuses the rest") {
      checks.foreach { check =>
        accepted.foreach(v => assert(check(v).isRight, s"refused: ${v.take(200)}"))
        refused.foreach(v => assert(check(v).isLeft, s"accepted: ${v.take(200)}"))
      }
    }

  rule(
    "printable ASCII",
    ClientId.either,
    State.either,
    Nonce.either,
    AuthorizationDetailType.either,
    AccessTokenId.either,
    ApprovalId.either,
    ClientSecret.either,
    AuthorizationCode.either,
    Code.either,
    AuthCode.either,
    AccessToken2.either,
    RefreshToken.either,
    Csrf.either
  )("a", "https://client.example", "two words", "~")("", "caf\u00e9", "a\nb", "a\u0000", "\u007f")

  rule("ErrorCode", ErrorCode.either)("invalid_grant", "a b")("", "a\"b", "a\\b", "a\nb")
  rule("ScopeToken", ScopeToken.either)("tickets:read", "!")("", "a b", "a\"b", "a\\b", "\u00e9")
  rule("Claim", Claim.either)("email", "https://example.com/claim")("", "  ")
  rule("ResourceUri2", ResourceUri2.either)("https://api.example/v1")("", "/v1", "https://api.example/#f")
  rule("Acr", Acr.either)("0", "urn:mace:incommon:iap:silver")("", "a b", "\u00e9")

  rule("RedirectUri", RedirectUri.either)(
    "https://client.example/cb?x=1",
    "http://127.0.0.1:8080/cb",
    "com.example.app:/cb"
  )("", "/cb", "https://client.example/cb#f", "javascript:alert(1)", "JavaScript:alert(1)", "data:text/html,x")

  rule("PKCE", CodeVerifier.either, CodeChallenge.either)("a" * 43, "A-._~9" * 8, "a" * 128)(
    "a" * 42,
    "a" * 129,
    "a" * 42 + "+"
  )

  rule(
    "base64url",
    Base64Url.either,
    PublicSessionId.either,
    RefreshTokenFamilyId.either,
    RequestUriReference.either,
    CredentialId.either
  )("ab", "abc", "abcd", "a-_9ab")("", "a", "abcde", "ab==", "a+b/", "ab\n")

  test("base64url text can be long") {
    assert(Base64Url.either("a" * 4_000_000).isRight)
    assert(Base64Url.either("a" * 4_000_001).isLeft)
    assert(CredentialId.either("a" * 1364).isRight)
    assert(CredentialId.either("a" * 1366).isLeft)
  }

  rule("cookies", SessionId.either, ConversationCookie.either, EdgeSession.either, SsoSession.either)("abc=", "a.b-c")(
    "",
    "a b",
    "a;b",
    "a,b",
    "a\"b",
    "a\r\nSet-Cookie: x"
  )

  rule("IdToken", IdToken.either)("a.b.c")("", "a.b.", "a.b", "a.b.c.d.e")
  rule("Password", Password.either)("p", "correct horse", "p\u00e4ss\ud83d\ude00")("", "a\nb", "a\u0000b")
  rule("OtpCode", OtpCode.either)("0000", "123456", "0123456789")(
    "",
    "123",
    "12345678901",
    "12a4",
    "\u0661\u0662\u0663\u0664"
  )

  rule("Login", Login.either)("ada", "ada@example.com", "\u0410\u0434\u0430")("", "  ", "a\nb")
  rule("Email", Email.either)("a@example.com", "a+b@mail.example.co.uk", "a" * 242 + "@example.com")(
    "",
    "a",
    "a@b",
    "a@@b.c",
    "a@b..c",
    "a b@c.d",
    "a@b.c\n",
    "a@b.c\u0000",
    "a" * 243 + "@example.com"
  )
  rule("Phone", Phone.either)("+4712345678", "+123456789012345")(
    "",
    "4712345678",
    "+0123456789",
    "+1234567890123456",
    "+1 234"
  )
  rule("names of people", FirstName.either, MiddleName.either, LastName.either)(
    "O",
    "Jos\u00e9",
    "Anne-Marie",
    "O'Neil",
    "O\u2019Neil",
    "\u0410\u0434\u0430"
  )("", " Ada", "Ada1", "<b>", "a\nb", "a" * 101)
  rule("PasskeyName", PasskeyName.either)("My phone", "x")("", " ", " x", "x ", "a\nb", "x" * 101)
  rule("OtpTemplate", OtpTemplate.either)("Your code is {{code}}")("", "Your code is")

  rule(
    "our own ids",
    TenantId.either,
    ResourceId.either,
    RoleId.either,
    EdgeId.either,
    EdgeGroupId.either,
    PartnerId.either,
    PresetId.either,
    FormId.either,
    AuditSource.either,
    ActorType.either
  )("a", "acme-2", "a" * 64)("", "Acme", "2acme", "a_b", "a/b", "a" * 65)
  rule("Permission", Permission.either, PermissionId.either)("read", "invoices:read", "a-b:c_d:e")(
    "",
    ":read",
    "a:",
    "a::b",
    "A:b",
    "a" * 129
  )
  rule("AuditKind", AuditKind.either)("token.issued", "a.b_c.d")("", "token", "token.", ".issued", "Token.issued")

  test("ids of users are version 7 UUIDs") {
    val v7      = UUID.fromString("018f0f2a-1c7b-7000-8000-000000000001")
    val v4      = UUID.fromString("018f0f2a-1c7b-4000-8000-000000000001")
    val variant = UUID.fromString("018f0f2a-1c7b-7000-c000-000000000001")
    List[UUID => Either[String, Any]](
      UserId.either,
      AuthId.either,
      UserAgentId.either,
      DeviceId.either,
      ResourceEndpointId.either
    ).foreach { check =>
      assert(check(v7).isRight)
      assert(check(v4).isLeft)
      assert(check(variant).isLeft)
    }
  }

  test("numbers, dates and durations have limits") {
    assert(PageLimit.either(1).isRight && PageLimit.either(500).isRight)
    assert(PageLimit.either(0).isLeft && PageLimit.either(501).isLeft)
    assert(PageOffset.either(0).isRight && PageOffset.either(-1).isLeft)
    assert(BirthDate.either(LocalDate.of(1900, 1, 1)).isRight)
    assert(BirthDate.either(LocalDate.of(1899, 12, 31)).isLeft)
    assert(IntendedLatency.either(Duration.Zero).isRight && IntendedLatency.either(-(1.milli)).isLeft)
  }

  private def bytes(size: Int): IArray[Byte] = IArray.fill(size)(7.toByte)

  test("bytes have a length") {
    assert(Digest.either(bytes(32)).isRight && Digest.either(bytes(31)).isLeft)
    assert(MAC.either(bytes(16)).isRight && MAC.either(bytes(15)).isLeft)
    assert(Salt.either(bytes(16)).isRight && Salt.either(bytes(15)).isLeft)
    assert(Secret.either(bytes(16)).isRight && Secret.either(bytes(15)).isLeft)
    assert(Secret.Bytes16.either(bytes(16)).isRight && Secret.Bytes16.either(bytes(17)).isLeft)
    assert(Secret.Bytes32.either(bytes(32)).isRight && Secret.Bytes32.either(bytes(33)).isLeft)
  }

  test("literals are checked while compiling") {
    assertEquals(ErrorCode.InvalidGrant: String, "invalid_grant")
    assertEquals(TenantId("acme"): String, "acme")
    assert(compileErrors("TenantId(\"Acme\")").contains("lower-case"))
    assert(compileErrors("PageLimit(501)").nonEmpty)
    assert(compileErrors("val t: TenantId = RoleId(\"admin\")").nonEmpty)
  }

  test("types with the same rule cannot be mixed up") {
    assert(compileErrors("val s: Scope = ScopeToken(\"a\")").nonEmpty)
    assert(compileErrors("val r: ResourceUri = ResourceUri2(\"https://api.example\")").nonEmpty)
    assert(RefreshAlreadyExchanged() == RefreshAlreadyExchanged())
  }

  private val credentials: List[Either[String, Matchable]] = List(
    ClientSecret.either("s3cr3t"),
    AuthorizationCode.either("s3cr3t"),
    Code.either("s3cr3t"),
    AuthCode.either("s3cr3t"),
    AccessToken2.either("s3cr3t"),
    RefreshToken.either("s3cr3t"),
    Csrf.either("s3cr3t"),
    IdToken.either("s3cr3t.a.b"),
    CodeVerifier.either("s3cr3t" * 8),
    RequestUriReference.either("s3cr3t"),
    Password.either("s3cr3t"),
    OtpCode.either("123456"),
    SessionId.either("s3cr3t"),
    ConversationCookie.either("s3cr3t"),
    EdgeSession.either("s3cr3t"),
    SsoSession.either("s3cr3t"),
    Secret.either(bytes(16)),
    Secret.Bytes16.either(bytes(16)),
    Secret.Bytes32.either(bytes(32))
  )

  test("credentials do not print their value") {
    credentials.foreach { result =>
      val credential = result.fold(message => fail(message), identity)
      assert(credential.toString.endsWith("([redacted])"), credential.getClass)
      assert(munitPrint(credential).endsWith("([redacted])"), credential.getClass)
      assert(!credential.isInstanceOf[Product], credential.getClass)
    }
    assertEquals(RefreshToken.either("s3cr3t").map(_.toString), Right("RefreshToken([redacted])"))
    assert(!RefreshToken.either("s3cr3t\n").toString.contains("s3cr3t"))
  }

  test("credentials are equal by kind and value") {
    assert(RefreshToken.either("a") == RefreshToken.either("a"))
    assert(RefreshToken.either("a") != RefreshToken.either("b"))
    assert(Secret.either(bytes(16)) == Secret.either(bytes(16)))
    assert(Secret.either(bytes(16)) != Secret.either(bytes(17)))
    assert(Secret.either(bytes(16)).hashCode == Secret.either(bytes(16)).hashCode)
    assert(!SsoSession.either("a").equals(EdgeSession.either("a")))
  }
}
