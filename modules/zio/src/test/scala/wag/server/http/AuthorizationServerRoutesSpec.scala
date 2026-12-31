package wag.server.http

import com.nimbusds.jose.util.{Base64URL, JSONObjectUtils}
import java.net.URLEncoder
import java.nio.charset.StandardCharsets.UTF_8
import java.time.Instant
import java.util.Map as JMap
import scala.concurrent.duration.MILLISECONDS
import scala.jdk.CollectionConverters.*
import zio.http.{Body, Request, Response, TestClient, URL}
import zio.stream.ZStream
import zio.test.{Spec, TestAspect, ZIOSpecDefault, ZTestLogger, assertTrue}
import zio.{Ref, Task, UIO, ULayer, ZIO, ZLayer}

import wag.Wag
import wag.model.*
import wag.server.AuthorizationServerConfig
import wag.server.agent.AgentDirectory
import wag.server.metadata.AuthorizationServerMetadata
import wag.server.policy.ClaimMappingPolicy
import wag.server.registration.{KeySource, WipKeyFetchConfig, WipKeyResolver, WipRegistrations}
import wag.server.token.{JwtAccessTokenIssuer, TokenEndpoint}
import wag.server.validation.{ReplayGuard, WagValidator}
import wag.testkit.Fixtures.*
import wag.testkit.ZioFixtures.*

object AuthorizationServerRoutesSpec extends ZIOSpecDefault {

  private val FormType = "application/x-www-form-urlencoded"

  private def run(
      request: Request,
      maxBodyBytes: ByteLimit = ByteLimit(64 * 1024)
  ): ZIO[TokenEndpoint, Nothing, Response] =
    ZIO.scoped[TokenEndpoint] {
      AuthorizationServerRoutes(AuthorizationServerMetadata.from(config), maxBodyBytes).runZIO(request)
    }

  private def encoded(params: (String, String)*): String =
    params.map((k, v) => s"$k=${URLEncoder.encode(v, UTF_8)}").mkString("&")

  private def post(body: Body, contentType: Option[String] = Some(FormType)): Request = {
    val request = Request.post(URL.root / "token", body)
    contentType.fold(request)(request.addHeader("Content-Type", _))
  }

  private def presenting(assertion: String, extra: (String, String)*): Request =
    post(Body.fromString(encoded((List("grant_type" -> Wag.GrantType, "assertion" -> assertion) ++ extra)*)))

  // Read with another JSON library than the one that wrote it, so the field names are really checked.
  private def json(response: Response): Task[JMap[String, Object]] =
    response.body.asString.map(JSONObjectUtils.parse)

  private def jwt(header: String, claims: String) =
    s"${Base64URL.encode(header)}.${Base64URL.encode(claims)}.${Base64URL.encode("sig")}"

  private val token = suite("POST /token")(
    test("returns a bearer token, no refresh token, and no-store") {
      for {
        wag      <- issue(wip().issueWag(agentId, asIssuer, claims = roles))
        response <- run(presenting(wag.value, "resource" -> apiUrl))
        body     <- json(response)
      } yield assertTrue(
        response.status.code == 200,
        response.headers.get("Content-Type") == Some("application/json"),
        response.headers.get("Cache-Control") == Some("no-store"),
        response.headers.get("Pragma") == Some("no-cache"),
        body.keySet.asScala.toSet == Set("access_token", "token_type", "expires_in", "scope"),
        JSONObjectUtils.getString(body, "token_type") == "Bearer",
        JSONObjectUtils.getLong(body, "expires_in") > 0L,
        JSONObjectUtils.getString(body, "scope") == "comments:write tickets:read"
      )
    }.provide(endpoint()),
    test("the content type may be written in any case, with parameters") {
      for {
        wag <- issue(wip().issueWag(agentId, asIssuer, claims = roles))
        body = Body.fromString(encoded("grant_type" -> Wag.GrantType, "assertion" -> wag.value))
        response <- run(post(body, Some("Application/X-WWW-Form-Urlencoded; charset=UTF-8")))
      } yield assertTrue(response.status.code == 200)
    }.provide(endpoint()),
    test("a repeated assertion is refused, not joined or dropped") {
      for {
        wag      <- issue(wip().issueWag(agentId, asIssuer, claims = roles))
        response <- run(presenting(wag.value, "assertion" -> wag.value))
        body     <- json(response)
      } yield assertTrue(
        response.status.code == 400,
        JSONObjectUtils.getString(body, "error") == "invalid_request",
        JSONObjectUtils.getString(body, "error_description").contains("more than once")
      )
    }.provide(endpoint()),
    test("errors are OAuth JSON with status 400 and no-store") {
      for {
        response <- run(presenting("junk"))
        body     <- json(response)
      } yield assertTrue(
        response.status.code == 400,
        response.headers.get("Cache-Control") == Some("no-store"),
        body.keySet.asScala.toSet == Set("error", "error_description"),
        JSONObjectUtils.getString(body, "error") == "invalid_grant"
      )
    }.provide(endpoint()),
    test("a body that is not form-encoded, or has no content type, is invalid_request") {
      for {
        other   <- run(post(Body.fromString("{}"), Some("application/json")))
        untyped <- run(post(Body.fromString("a=b"), None))
        broken  <- run(post(Body.fromString("a=%zz")))
        errors  <- ZIO.foreach(List(other, untyped, broken))(json)
      } yield assertTrue(
        List(other, untyped, broken).map(_.status.code) == List(400, 400, 400),
        errors.map(JSONObjectUtils.getString(_, "error")).distinct == List("invalid_request")
      )
    }.provide(endpoint()),
    test("a streamed body over maxBodyBytes is refused with 413, without reading the rest of it") {
      for {
        read <- Ref.make(0)
        endless = ZStream.repeat('a'.toByte).rechunk(256).mapChunksZIO(c => read.update(_ + c.size).as(c))
        response <- run(post(Body.fromStreamChunked(endless)), ByteLimit(1024))
        body     <- json(response)
        n        <- read.get
      } yield assertTrue(
        response.status.code == 413,
        JSONObjectUtils.getString(body, "error") == "invalid_request",
        n <= 1024 + 256
      )
    }.provide(endpoint()),
    test("error_description keeps to the characters RFC 6749 allows") {
      val header = s"""{"alg":"ES256","typ":"${Wag.JwtType}"}"""
      for {
        quoted  <- run(presenting(jwt(header, """{"iss":"a\"b\\cé"}"""))).flatMap(json)
        unicode <- run(presenting(jwt(header, """{"iss":"\ud800"}"""))).flatMap(json)
      } yield {
        val descriptions = List(quoted, unicode).map(JSONObjectUtils.getString(_, "error_description"))
        assertTrue(
          descriptions.head.endsWith("for a?b?c?"),
          descriptions.last.endsWith("for ?"),
          descriptions.mkString.forall(c => c >= 0x20 && c <= 0x7e && c != '"' && c != '\\')
        )
      }
    }.provide(endpoint())
  )

  // A JWK Set URL that neither the static resolver nor a client with no answers can fetch: the keys are unavailable.
  private def unreachable(cfg: AuthorizationServerConfig, keys: ULayer[WipKeyResolver] = WipKeyResolver.static) = {
    val url = KeySource.JwksUrl(HttpsUrl("https://acme.agents.platform.example/jwks"))
    endpoint(cfg = cfg, registrations = WipRegistrations.unsafe(acmeRegistration.copy(keySource = url)), keys = keys)
  }

  private val fetching: ULayer[WipKeyResolver] =
    ZLayer.make[WipKeyResolver](TestClient.layer, ZLayer.succeed(WipKeyFetchConfig.Default), WipKeyResolver.http)

  private val present =
    issue(wip().issueWag(agentId, asIssuer, claims = roles)).flatMap(w => run(presenting(w.value)))

  private val unavailable = suite("when something the AS needs is down")(
    test("503 temporarily_unavailable says when to retry") {
      for {
        response <- present
        body     <- json(response)
      } yield assertTrue(
        response.status.code == 503,
        JSONObjectUtils.getString(body, "error") == "temporarily_unavailable",
        response.headers.get("Retry-After") == Some("30")
      )
    }.provide(unreachable(config)),
    test("Retry-After is rounded up to whole seconds") {
      present.map(r => assertTrue(r.headers.get("Retry-After") == Some("2")))
    }.provide(unreachable(config.copy(retryAfter = PositiveDuration(1500, MILLISECONDS)))),
    test("a failed key fetch is logged with the request id the caller gets back") {
      val routes = AuthorizationServerRoutes(AuthorizationServerMetadata.from(config)) @@ RequestIdMiddleware
      for {
        wag      <- issue(wip().issueWag(agentId, asIssuer, claims = roles))
        response <- ZIO.scoped[TokenEndpoint](routes.runZIO(presenting(wag.value)))
        lines    <- ZTestLogger.logOutput.map(_.filter(_.annotations.contains("registration")).toList)
        id = response.headers.get("X-Request-Id")
      } yield assertTrue(
        response.status.code == 503,
        id.isDefined,
        lines.map(_.annotations.get("requestId")) == List(id)
      )
    }.provide(unreachable(config, fetching)),
    test("a replay store that cannot be reached gives a 500 with no token and no details") {
      for {
        response <- present
        body     <- response.body.asString
      } yield assertTrue(response.status.code == 500, !body.contains("access_token"), !body.contains("redis-1"))
    }.provide(
      ZLayer.make[TokenEndpoint](
        TokenEndpoint.layer,
        WagValidator.layer,
        brokenReplayGuard,
        AgentDirectory.inMemory,
        WipKeyResolver.static,
        ClaimMappingPolicy.layer(rules),
        JwtAccessTokenIssuer.layer(asKey),
        ZLayer.succeed(config),
        ZLayer.succeed(WipRegistrations.unsafe(acmeRegistration))
      )
    )
  )

  private def brokenReplayGuard: ULayer[ReplayGuard] = ZLayer.succeed[ReplayGuard] {
    new ReplayGuard {
      def firstUse(registration: RegistrationId, jti: JwtId, acceptedUntil: Instant, now: Instant): UIO[Boolean] =
        ZIO.die(IllegalStateException("cannot connect to redis-1"))
    }
  }

  private val metadata = test("metadata advertises the WAG grant profile and jwt-bearer (section 8)") {
    for {
      response <- run(Request.get(URL.root / ".well-known" / "oauth-authorization-server"))
      body     <- json(response)
    } yield assertTrue(
      response.status.code == 200,
      JSONObjectUtils.getString(body, "issuer") == asIssuer.value,
      JSONObjectUtils.getString(body, "token_endpoint") == config.tokenEndpoint.value,
      JSONObjectUtils.getStringList(body, "grant_types_supported").asScala.toList == List(Wag.GrantType),
      JSONObjectUtils.getStringList(body, "authorization_grant_profiles_supported").asScala.toList ==
        List(Wag.GrantProfile),
      !body.containsKey("jwks_uri")
    )
  }.provide(endpoint())

  // The fixtures build JWTs with the real time.
  def spec: Spec[Any, Any] =
    suite("AuthorizationServerRoutes")(token, unavailable, metadata) @@ TestAspect.withLiveClock
}
