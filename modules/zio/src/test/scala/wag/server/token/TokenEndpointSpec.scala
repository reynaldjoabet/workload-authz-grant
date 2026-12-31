package wag.server.token

import com.nimbusds.jose.crypto.{ECDSAVerifier, MACSigner}
import com.nimbusds.jose.{JOSEObjectType, JWSAlgorithm, JWSHeader}
import com.nimbusds.jwt.{JWTClaimsSet, SignedJWT}
import java.time.Instant
import java.util.Date
import scala.concurrent.duration.DurationInt
import scala.jdk.CollectionConverters.*
import zio.ZIO
import zio.test.{Spec, TestAspect, ZIOSpecDefault, assertTrue}

import wag.Wag
import wag.model.*
import wag.provider.WorkloadIdentityProvider
import wag.server.policy.PermissionRule
import wag.server.registration.{KeySource, WipRegistration, WipRegistrations}
import wag.testkit.Fixtures.*
import wag.testkit.ZioFixtures.*

object TokenEndpointSpec extends ZIOSpecDefault {

  private val both = scopes("tickets:read", "comments:write")

  private val happyPath = suite("happy path")(
    test("an unseen agent gets an access token with no client registration") {
      trade(scope = both, extra = List("resource" -> apiUrl)).map { t =>
        val at = SignedJWT.parse(t.accessToken.value)
        val c  = at.getJWTClaimsSet
        assertTrue(
          t.tokenType == "Bearer",
          t.scope == both,
          t.expiresIn > 0 && t.expiresIn <= 60,
          at.verify(ECDSAVerifier(asKey.toPublicJWK)),
          c.getIssuer == asIssuer.value,
          c.getAudience.asScala.toList == List(apiUrl),
          c.getSubject == "acme/agent/7f3d9as3",
          c.getStringClaim("wip_iss") == wipIssuer.value,
          c.getStringClaim("agent_sub") == agentId.value
        )
      }
    }.provide(endpoint()),
    test("each new agent is accepted on first assertion, with no AS-side setup") {
      ZIO
        .foreach(List(AgentId("agent/a"), AgentId("agent/b"), AgentId("agent/c")))(a => trade(a))
        .map(ts => assertTrue(ts.forall(_.scope == both)))
    }.provide(endpoint()),
    test("the access token never outlives the WAG") {
      trade(from = WorkloadIdentityProvider(wipIssuer, wipKey, lifetime = 20.seconds))
        .map(t => assertTrue(t.expiresIn <= 20))
    }.provide(endpoint()),
    test("aud may be the AS token endpoint URL instead of its issuer id") {
      handle(form(craft(claimSet = claims().audience(tokenEndpointUrl.value).build()))).map(t =>
        assertTrue(t.scope == both)
      )
    }.provide(endpoint()),
    test("typ is compared as a media type: case-insensitive, application/ optional") {
      ZIO
        .foreach(List("application/oauth-wag+jwt", "OAuth-WAG+JWT"))(typ => handle(form(craft(typ = Some(typ)))))
        .map(ts => assertTrue(ts.size == 2))
    }.provide(endpoint())
  )

  private val trust = suite("trust in the WIP")(
    test("an issuer with no registration is refused, and the AS administrator must act") {
      handle(form(craft(claimSet = claims().issuer("https://evil.example").build()))).either
        .map(failsWith(_, "invalid_grant", "AS administrator must act"))
    }.provide(endpoint()),
    test("iss is compared as an exact string") {
      handle(form(craft(claimSet = claims().issuer(wipIssuer.value + "/").build()))).either
        .map(failsWith(_, "invalid_grant"))
    }.provide(endpoint()),
    test("a JWT that is not typed as a WAG is refused, and the Platform must act") {
      for {
        a <- handle(form(craft(typ = Some("JWT")))).either
        b <- handle(form(craft(typ = None))).either
      } yield failsWith(a, "invalid_grant", "Platform must act") && failsWith(b, "invalid_grant", "Platform must act")
    }.provide(endpoint()),
    test("a WAG signed by any key but the registered one is refused") {
      val impostor = ecKey(wipKey.getKeyID) // same kid, different key
      handle(form(craft(key = impostor))).either.map(failsWith(_, "invalid_grant", "signature"))
    }.provide(endpoint()),
    test("a key embedded in the header (jwk) is never trusted") {
      val attacker = ecKey("attacker")
      handle(form(craft(key = attacker, header = _.jwk(attacker.toPublicJWK)))).either
        .map(failsWith(_, "invalid_grant", "no registered key"))
    }.provide(endpoint()),
    test("symmetric algorithms are refused") {
      val header = JWSHeader.Builder(JWSAlgorithm.HS256).`type`(JOSEObjectType(Wag.JwtType)).build()
      val jwt    = SignedJWT(header, claims().build())
      jwt.sign(MACSigner(Array.fill[Byte](32)(7)))
      handle(form(jwt.serialize())).either.map(failsWith(_, "invalid_grant", "HS256"))
    }.provide(endpoint())
  )

  private val claimChecks = suite("claims")(
    test("a WAG for another AS is refused, and aud must be a single value") {
      for {
        other <- handle(form(craft(claimSet = claims().audience("https://other-as.example").build()))).either
        two   <- handle(
          form(craft(claimSet = claims().audience(List(asIssuer.value, "https://other-as.example").asJava).build()))
        ).either
      } yield failsWith(other, "invalid_grant", "aud") && failsWith(two, "invalid_grant", "single value")
    }.provide(endpoint()),
    test("an expired WAG is refused") {
      handle(form(craft(claimSet = claims(Instant.now().minusSeconds(3600)).build()))).either
        .map(failsWith(_, "invalid_grant", "expired"))
    }.provide(endpoint()),
    test("missing sub, jti or exp are refused") {
      def without(change: JWTClaimsSet.Builder => JWTClaimsSet.Builder) =
        handle(form(craft(claimSet = change(JWTClaimsSet.Builder(claims().build())).build()))).either
      for {
        sub <- without(_.subject(null))
        jti <- without(_.jwtID(null))
        exp <- without(_.expirationTime(null))
      } yield failsWith(sub, "invalid_grant", "sub is missing") &&
        failsWith(jti, "invalid_grant", "jti is missing") &&
        failsWith(exp, "invalid_grant", "exp is missing")
    }.provide(endpoint()),
    test("by default a WAG may last 5 minutes, and no longer (local hardening)") {
      val now                   = Instant.now()
      def lasting(seconds: Int) =
        craft(claimSet = claims(now).expirationTime(Date.from(now.plusSeconds(seconds.toLong))).build())
      for {
        allowed <- handle(form(lasting(300)))
        tooLong <- handle(form(lasting(301))).either
      } yield assertTrue(allowed.scope == both) && failsWith(tooLong, "invalid_grant", "lifetime")
    }.provide(endpoint()),
    test("an expired WAG within clock skew is recorded but cannot mint a token") {
      val now  = Instant.now()
      val late = craft(claimSet = claims(now.minusSeconds(100)).expirationTime(Date.from(now.minusSeconds(5))).build())
      for {
        first  <- handle(form(late)).either
        second <- handle(form(late)).either
      } yield failsWith(first, "invalid_grant", "expired") && failsWith(second, "invalid_grant", "jti was already used")
    }.provide(endpoint()),
    test("a WAG with an empty scope claim is refused, not given every scope") {
      for {
        empty <- handle(form(craft(claimSet = claims().claim("scope", "").build()))).either
        blank <- handle(form(craft(claimSet = claims().claim("scope", "  ").build()))).either
      } yield failsWith(empty, "invalid_grant", "Platform must act") && failsWith(blank, "invalid_grant")
    }.provide(endpoint())
  )

  private val policy = suite("policy")(
    test("the AS grants the allowed subset of the asserted scopes") {
      trade(scope = scopes("tickets:read", "admin")).map(t => assertTrue(t.scope == scopes("tickets:read")))
    }.provide(endpoint()),
    test("only disallowed scopes give invalid_scope") {
      trade(scope = scopes("admin")).either.map(failsWith(_, "invalid_scope"))
    }.provide(endpoint()),
    test("a scope request parameter can only narrow the asserted scopes") {
      for {
        narrowed <- trade(scope = both, extra = List("scope" -> "tickets:read"))
        widened  <- trade(scope = scopes("tickets:read"), extra = List("scope" -> "comments:write")).either
      } yield assertTrue(narrowed.scope == scopes("tickets:read")) && failsWith(widened, "invalid_scope")
    }.provide(endpoint()),
    test("an unknown resource gives invalid_target") {
      trade(extra = List("resource" -> "https://logs.saas.example/")).either.map(failsWith(_, "invalid_target"))
    }.provide(endpoint()),
    test("the AS may require the resource parameter") {
      trade().either.map(failsWith(_, "invalid_target"))
    }.provide(endpoint(cfg = config.copy(requireResource = true))),
    test("an agent without a mapped claim holds no permission") {
      issue(wip().issueWag(agentId, asIssuer, claims = Map(ClaimName("roles") -> List("marketing"))))
        .flatMap(w => handle(form(w)).either)
        .map(failsWith(_, "invalid_grant", "AS administrator must act"))
    }.provide(endpoint()),
    test("a registration can cap how many new agents it accepts") {
      for {
        a  <- trade(AgentId("agent/1"))
        b  <- trade(AgentId("agent/2")).either
        a2 <- trade(AgentId("agent/1")) // known agents keep working
      } yield assertTrue(a.scope == both, a2.scope == both) && failsWith(b, "invalid_grant", "no more new Agents")
    }.provide(
      endpoint(registrations = WipRegistrations.unsafe(acmeRegistration.copy(maxAgents = Some(AgentLimit(1)))))
    ),
    test("an unauthorized agent does not use up a registration's maxAgents") {
      for {
        denied <- issue(
          wip().issueWag(AgentId("agent/no-role"), asIssuer, claims = Map(ClaimName("roles") -> List("other")))
        )
          .flatMap(w => handle(form(w)).either)
        allowed <- trade(AgentId("agent/allowed"))
      } yield failsWith(denied, "invalid_grant") && assertTrue(allowed.scope == both)
    }.provide(
      endpoint(registrations = WipRegistrations.unsafe(acmeRegistration.copy(maxAgents = Some(AgentLimit(1)))))
    )
  )

  private def tenant(name: String) = DifferentiatingClaim(ClaimName("tenant"), name)

  private val globex = RegistrationId("globex")

  private val sharedIssuers = suite("shared issuers")(
    test("WIPs sharing an issuer id are told apart by the tenant claim") {
      for {
        // Same sub, two registrations: two different agents with different permissions.
        asAcme   <- trade(from = wip(Some(tenant("acme"))))
        asGlobex <- trade(from = wip(Some(tenant("globex"))))
        none     <- trade().either
        unknown  <- trade(from = wip(Some(tenant("initech")))).either
      } yield assertTrue(asAcme.scope == both, asGlobex.scope == scopes("tickets:read")) &&
        failsWith(none, "invalid_grant") && failsWith(unknown, "invalid_grant")
    }.provide(
      endpoint(
        registrations = WipRegistrations.unsafe(
          acmeRegistration.copy(differentiatingClaim = Some(tenant("acme"))),
          WipRegistration(globex, wipIssuer, KeySource.Jwks(jwks(wipKey)), Some(tenant("globex")))
        ),
        policyRules = rules ++ Map(
          globex -> List(PermissionRule(PolicyClaimName("roles"), "databases-team", api, scopes("tickets:read")))
        )
      )
    )
  )

  private val requestShape = suite("request shape")(
    test("request errors: wrong grant type, missing assertion, repeated parameters") {
      for {
        wag <- issue(wip().issueWag(agentId, asIssuer, claims = roles))
        a   <- handle(Map("grant_type" -> List("client_credentials"), "assertion" -> List(wag.value))).either
        b   <- handle(Map("grant_type" -> List(Wag.GrantType))).either
        c   <- handle(Map("grant_type" -> List(Wag.GrantType), "assertion" -> List(wag.value, wag.value))).either
        d   <- handle(form("not-a-jwt")).either
      } yield failsWith(a, "unsupported_grant_type") && failsWith(b, "invalid_request") &&
        failsWith(c, "invalid_request") && failsWith(d, "invalid_grant")
    }.provide(endpoint()),
    test("client_id is ignored: it carries no meaning for this grant") {
      trade(extra = List("client_id" -> "whatever")).map(t => assertTrue(t.scope == both))
    }.provide(endpoint())
  )

  // The fixtures build JWTs with the real time.
  def spec: Spec[Any, Any] =
    suite("TokenEndpoint")(happyPath, trust, claimChecks, policy, sharedIssuers, requestShape) @@
      TestAspect.withLiveClock
}
