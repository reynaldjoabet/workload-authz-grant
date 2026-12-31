package wag.server.http

import cats.effect.IO
import scala.util.chaining.*
import com.nimbusds.jose.util.{Base64URL, JSONObjectUtils}
import munit.CatsEffectSuite
import org.http4s.client.Client
import org.http4s.implicits.*
import org.http4s.{HttpApp, MediaType, Method, Request, Response, Status, UrlForm}
import org.typelevel.ci.CIString
import org.typelevel.log4cats.LoggerFactory
import org.typelevel.log4cats.testing.TestingLoggerFactory
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*

import wag.Wag
import wag.model.*
import wag.server.http.*
import wag.server.metadata.AuthorizationServerMetadata
import wag.server.registration.{KeySource, WipKeyResolver, WipRegistrations}
import wag.testkit.CatsFixtures.*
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
      resp      <- routes.run(
        post(UrlForm("grant_type" -> Wag.GrantType, "assertion" -> assertion.value, "resource" -> apiUrl))
      )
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
    val header    = Base64URL.encode(s"""{"alg":"ES256","typ":"${Wag.JwtType}"}""")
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
    val header    = Base64URL.encode(s"""{"alg":"ES256","typ":"${Wag.JwtType}"}""")
    val assertion = s"$header.${Base64URL.encode("""{"iss":"a\"b\\cé"}""")}.c2ln"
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

  test("503 temporarily_unavailable says when to retry, rounded up to whole seconds; other errors do not") {
    // A JWK Set URL that the static resolver cannot fetch: the keys are unavailable.
    val unreachable =
      acmeRegistration.copy(keySource = KeySource.JwksUrl(HttpsUrl("https://acme.agents.platform.example/jwks")))
    def routes(retryAfter: PositiveDuration) =
      endpoint(
        cfg = config.copy(retryAfter = retryAfter),
        registrations = WipRegistrations.unsafe(unreachable),
        keys = WipKeyResolver.static[IO]
      ).map(ep => AuthorizationServerRoutes[IO](ep, AuthorizationServerMetadata.from(config)).orNotFound)
    def retryAfterOf(resp: Response[IO]) = resp.headers.get(CIString("Retry-After")).map(_.head.value)
    for {
      wag <- wip().issueWag(agentId, asIssuer, claims = roles)
      request = post(UrlForm("grant_type" -> Wag.GrantType, "assertion" -> wag.value))
      default <- config.retryAfter.pipe(routes).flatMap(_.run(request))
      body    <- json(default)
      rounded <- routes(PositiveDuration(1500, MILLISECONDS)).flatMap(_.run(request))
      refused <- app.flatMap(_.run(post(UrlForm("grant_type" -> Wag.GrantType, "assertion" -> "junk"))))
    } yield {
      assertEquals(default.status.code, 503)
      assertEquals(JSONObjectUtils.getString(body, "error"), "temporarily_unavailable")
      assertEquals(retryAfterOf(default), Some("30"))
      assertEquals(retryAfterOf(rounded), Some("2"))
      assertEquals(refused.status.code, 400)
      assertEquals(retryAfterOf(refused), None)
    }
  }

  test("a failed key fetch is logged with the request id the caller gets back") {
    val logs    = TestingLoggerFactory.atomic[IO]()
    val down    = Client.fromHttpApp(HttpApp.pure[IO](Response[IO](Status.BadGateway)))
    val fetched =
      acmeRegistration.copy(keySource = KeySource.JwksUrl(HttpsUrl("https://acme.agents.platform.example/jwks")))
    for {
      ids  <- RequestIdMiddleware.make[IO](using summon, summon, logs)
      keys <- {
        given LoggerFactory[IO] = ids.loggerFactory
        WipKeyResolver.http[IO](down)
      }
      ep <- endpoint(registrations = WipRegistrations.unsafe(fetched), keys = keys)
      app = ids(AuthorizationServerRoutes[IO](ep, AuthorizationServerMetadata.from(config)).orNotFound)
      wag      <- wip().issueWag(agentId, asIssuer, claims = roles)
      response <- app.run(post(UrlForm("grant_type" -> Wag.GrantType, "assertion" -> wag.value)))
      lines    <- logs.logged
    } yield {
      val id = response.headers.get(CIString("X-Request-Id")).map(_.head.value)
      assertEquals(response.status.code, 503)
      assert(id.isDefined)
      assertEquals(
        lines.map(l => (l.loggerName, l.ctx.get("requestId"))),
        Vector((WipKeyResolver.LoggerName, id), (RequestIdMiddleware.LoggerName, id))
      )
      assertEquals(lines.head.ctx.get("registration"), Some(fetched.id: String))
    }
  }
}
