package wag.server.http

import cats.effect.IO
import com.nimbusds.jose.util.{Base64URL, JSONObjectUtils}
import munit.CatsEffectSuite
import org.http4s.implicits.*
import org.http4s.{MediaType, Method, Request, Response, UrlForm}
import org.typelevel.ci.CIString
import scala.jdk.CollectionConverters.*

import wag.Wag
import wag.model.*
import wag.server.http.*
import wag.server.metadata.AuthorizationServerMetadata
import wag.testkit.Fixtures.*
class AuthorizationServerRoutesSuite extends CatsEffectSuite {

  private def app =
    endpoint().map(ep => AuthorizationServerRoutes[IO](ep, AuthorizationServerMetadata.from(config)).orNotFound)

  // Read with another JSON library than the one that wrote it, so the field names are really checked.
  private def json(resp: Response[IO]) = {
    assertEquals(resp.contentType.map(_.mediaType), Some(MediaType.application.json))
    resp.as[String].map(JSONObjectUtils.parse)
  }

  private def post(form: UrlForm) = Request[IO](Method.POST, uri"/token").withEntity(form)

  test("POST /token returns a bearer token, no refresh token, and no-store") {
    for {
      routes    <- app
      assertion <- wip().issueWag(agentId, asIssuer, claims = roles)
      resp <- routes.run(post(UrlForm("grant_type" -> Wag.GrantType, "assertion" -> assertion, "resource" -> apiUrl)))
      body <- json(resp)
    } yield {
      assertEquals(resp.status.code, 200)
      assertEquals(resp.headers.get(CIString("Cache-Control")).map(_.head.value), Some("no-store"))
      assertEquals(resp.headers.get(CIString("Pragma")).map(_.head.value), Some("no-cache"))
      assertEquals(body.keySet.asScala.toSet, Set("access_token", "token_type", "expires_in", "scope"))
      assertEquals(JSONObjectUtils.getString(body, "token_type"), "Bearer")
      assert(JSONObjectUtils.getLong(body, "expires_in") > 0L)
      assertEquals(JSONObjectUtils.getString(body, "scope"), "comments:write tickets:read")
    }
  }

  test("errors are OAuth JSON with status 400") {
    for {
      routes <- app
      resp   <- routes.run(post(UrlForm("grant_type" -> Wag.GrantType, "assertion" -> "junk")))
      body   <- json(resp)
    } yield {
      assertEquals(resp.status.code, 400)
      assertEquals(body.keySet.asScala.toSet, Set("error", "error_description"))
      assertEquals(JSONObjectUtils.getString(body, "error"), "invalid_grant")
    }
  }

  test("an assertion with broken Unicode still gets an OAuth error") {
    val header    = Base64URL.encode("""{"alg":"ES256"}""")
    val assertion = s"$header.${Base64URL.encode("""{"iss":"\ud800"}""")}.${Base64URL.encode("sig")}"
    for {
      routes <- app
      resp   <- routes.run(post(UrlForm("grant_type" -> Wag.GrantType, "assertion" -> assertion)))
      body   <- json(resp)
    } yield {
      assertEquals(resp.status.code, 400)
      val description = JSONObjectUtils.getString(body, "error_description")
      assert(description.endsWith("for ?"), description)
    }
  }

  test("a body that is not form-encoded is invalid_request") {
    for {
      routes <- app
      resp   <- routes.run(Request[IO](Method.POST, uri"/token").withEntity("{}"))
      body   <- json(resp)
    } yield assertEquals(JSONObjectUtils.getString(body, "error"), "invalid_request")
  }

  test("metadata advertises the WAG grant profile and jwt-bearer (section 8)") {
    for {
      routes <- app
      resp   <- routes.run(Request[IO](Method.GET, uri"/.well-known/oauth-authorization-server"))
      body   <- json(resp)
    } yield {
      assertEquals(JSONObjectUtils.getString(body, "issuer"), asIssuer.value: String)
      assertEquals(JSONObjectUtils.getString(body, "token_endpoint"), config.tokenEndpoint.value: String)
      assertEquals(JSONObjectUtils.getStringList(body, "grant_types_supported").asScala.toList, List(Wag.GrantType))
      assertEquals(
        JSONObjectUtils.getStringList(body, "authorization_grant_profiles_supported").asScala.toList,
        List(Wag.GrantProfile)
      )
      assert(!body.containsKey("jwks_uri"))
    }
  }

  test("a body over maxBodyBytes is refused with 413, and one without a content type with 400") {
    val big = UrlForm("grant_type" -> Wag.GrantType, "assertion" -> ("a" * 2048))
    for {
      ep <- endpoint()
      routes = AuthorizationServerRoutes[IO](ep, AuthorizationServerMetadata.from(config), ByteLimit(1024)).orNotFound
      tooBig  <- routes.run(post(big))
      body    <- json(tooBig)
      untyped <- routes.run(post(big).removeHeader[org.http4s.headers.`Content-Type`])
    } yield {
      assertEquals(tooBig.status.code, 413)
      assertEquals(JSONObjectUtils.getString(body, "error"), "invalid_request")
      assertEquals(untyped.status.code, 400)
    }
  }

  test("error_description keeps to the characters RFC 6749 allows") {
    val assertion = s"${Base64URL.encode("""{"alg":"ES256"}""")}.${Base64URL.encode("""{"iss":"a\"b\\cé"}""")}.c2ln"
    for {
      routes <- app
      resp   <- routes.run(post(UrlForm("grant_type" -> Wag.GrantType, "assertion" -> assertion)))
      body   <- json(resp)
    } yield {
      val description = JSONObjectUtils.getString(body, "error_description")
      assert(description.endsWith("for a?b?c?"), description)
      assert(description.forall(c => c >= 0x20 && c <= 0x7e && c != '"' && c != '\\'), description)
    }
  }
}
