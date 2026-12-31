package wag.server.token

import cats.effect.IO
import cats.syntax.all.*
import com.nimbusds.jose.crypto.{ECDSAVerifier, MACSigner}
import com.nimbusds.jose.{JOSEObjectType, JWSAlgorithm, JWSHeader}
import com.nimbusds.jwt.{JWTClaimsSet, SignedJWT}
import io.github.iltotore.iron.*
import java.time.Instant
import java.util.Date
import munit.CatsEffectSuite
import scala.jdk.CollectionConverters.*

import wag.Wag
import wag.model.*
import wag.provider.*
import wag.server.policy.*
import wag.server.registration.*
import wag.server.token.*
import wag.testkit.CatsFixtures.*
import wag.testkit.Fixtures.*

class TokenEndpointSuite extends CatsEffectSuite {

  private def issueWag(scope: Set[Scope] = Set.empty): IO[Assertion] =
    wip().issueWag(
      agentId,
      asIssuer,
      scope = scope,
      nickname = Some(Nickname("Database Migration helper")),
      claims = roles
    )

  // ---------------------------------------------------------------- happy path

  test("an unseen agent gets an access token with no client registration") {
    for {
      ep  <- endpoint()
      wag <- issueWag(scopes("tickets:read", "comments:write"))
      res <- ep.handle(form(wag, "resource" -> apiUrl))
    } yield {
      val t = tokenOf(res)
      assertEquals(t.tokenType, "Bearer")
      assertEquals(t.scope, scopes("tickets:read", "comments:write"))
      assert(t.expiresIn > 0 && t.expiresIn <= 60, s"expires_in ${t.expiresIn}")

      val at = SignedJWT.parse(t.accessToken.value)
      assert(at.verify(ECDSAVerifier(asKey.toPublicJWK)))
      val c = at.getJWTClaimsSet
      assertEquals(c.getIssuer, asIssuer.value)
      assertEquals(c.getAudience.asScala.toList, List(apiUrl))
      assertEquals(c.getSubject, "acme/agent/7f3d9as3")
      assertEquals(c.getStringClaim("wip_iss"), wipIssuer.value)
      assertEquals(c.getStringClaim("agent_sub"), agentId.value)
    }
  }

  test("each new agent is accepted on first assertion, with no AS-side setup") {
    for {
      ep      <- endpoint()
      results <- List(AgentId("agent/a"), AgentId("agent/b"), AgentId("agent/c")).traverse { sub =>
        wip().issueWag(sub, asIssuer, claims = roles).flatMap(w => ep.handle(form(w)))
      }
    } yield results.foreach(r => assertEquals(tokenOf(r).scope, scopes("tickets:read", "comments:write")))
  }

  test("the access token never outlives the WAG") {
    val shortLived =
      WorkloadIdentityProvider[IO](wipIssuer, wipKey, lifetime = scala.concurrent.duration.Duration(20, "s"))
    for {
      ep  <- endpoint()
      wag <- shortLived.issueWag(agentId, asIssuer, claims = roles)
      res <- ep.handle(form(wag))
    } yield assert(tokenOf(res).expiresIn <= 20)
  }

  test("aud may be the AS token endpoint URL instead of its issuer id") {
    val wag = craft(claimSet = claims().audience(tokenEndpointUrl.value).build())
    endpoint().flatMap(_.handle(form(wag))).map(r => expectToken(r))
  }

  test("typ is compared as a media type: case-insensitive, application/ optional") {
    for {
      ep <- endpoint()
      a  <- ep.handle(form(craft(typ = Some("application/oauth-wag+jwt"))))
      b  <- ep.handle(form(craft(typ = Some("OAuth-WAG+JWT"))))
    } yield { expectToken(a); expectToken(b) }
  }

  // ------------------------------------------------------------ trust in the WIP

  test("an issuer with no registration is refused, and the AS administrator must act") {
    val other = craft(claimSet = claims().issuer("https://evil.example").build())
    endpoint().flatMap(_.handle(form(other))).map { r =>
      val e = errorOf(r, "invalid_grant")
      assert(e.description.startsWith("AS administrator must act"), e.description)
    }
  }

  test("iss is compared as an exact string") {
    val trailingSlash = craft(claimSet = claims().issuer(wipIssuer.value + "/").build())
    endpoint().flatMap(_.handle(form(trailingSlash))).map(r => expectError(r, "invalid_grant"))
  }

  test("a JWT that is not typed as a WAG is refused, and the Platform must act") {
    for {
      ep <- endpoint()
      a  <- ep.handle(form(craft(typ = Some("JWT"))))
      b  <- ep.handle(form(craft(typ = None)))
    } yield List(a, b).foreach { r =>
      assert(errorOf(r, "invalid_grant").description.startsWith("Platform must act"))
    }
  }

  test("a WAG signed by any key but the registered one is refused") {
    val impostor = ecKey(wipKey.getKeyID) // same kid, different key
    endpoint().flatMap(_.handle(form(craft(key = impostor)))).map(r => expectError(r, "invalid_grant"))
  }

  test("a key embedded in the header (jwk) is never trusted") {
    val attacker = ecKey("attacker")
    val wag      = craft(key = attacker, header = _.jwk(attacker.toPublicJWK))
    endpoint().flatMap(_.handle(form(wag))).map(r => expectError(r, "invalid_grant"))
  }

  test("symmetric algorithms are refused") {
    val header = JWSHeader.Builder(JWSAlgorithm.HS256).`type`(JOSEObjectType(Wag.JwtType)).build()
    val jwt    = SignedJWT(header, claims().build())
    jwt.sign(MACSigner(Array.fill[Byte](32)(7)))
    endpoint().flatMap(_.handle(form(jwt.serialize()))).map { r =>
      assert(errorOf(r, "invalid_grant").description.contains("HS256"))
    }
  }

  // ------------------------------------------------------------------ claims

  test("a WAG for another AS is refused") {
    val wag = craft(claimSet = claims().audience("https://other-as.example").build())
    endpoint().flatMap(_.handle(form(wag))).map(r => expectError(r, "invalid_grant"))
  }

  test("aud must be a single value") {
    val wag = craft(claimSet = claims().audience(List(asIssuer.value, "https://other-as.example").asJava).build())
    endpoint().flatMap(_.handle(form(wag))).map(r => expectError(r, "invalid_grant"))
  }

  test("an expired WAG is refused") {
    val past = Instant.now().minusSeconds(3600)
    val wag  = craft(claimSet = claims(past).build())
    endpoint().flatMap(_.handle(form(wag))).map { r =>
      assert(errorOf(r, "invalid_grant").description.contains("expired"))
    }
  }

  test("missing sub, jti or exp are refused") {
    val now    = Instant.now()
    val broken = List(
      JWTClaimsSet.Builder(claims(now).build()).subject(null).build(),
      JWTClaimsSet.Builder(claims(now).build()).jwtID(null).build(),
      JWTClaimsSet.Builder(claims(now).build()).expirationTime(null).build()
    )
    endpoint().flatMap(ep => broken.traverse(c => ep.handle(form(craft(claimSet = c))))).map { rs =>
      rs.foreach(r => expectError(r, "invalid_grant"))
    }
  }

  test("by default a WAG may last 5 minutes, and no longer (local hardening)") {
    val now                   = Instant.now()
    def lasting(seconds: Int) =
      craft(claimSet = claims(now).expirationTime(Date.from(now.plusSeconds(seconds.toLong))).build())
    for {
      ep      <- endpoint()
      allowed <- ep.handle(form(lasting(300)))
      tooLong <- ep.handle(form(lasting(301)))
    } yield {
      expectToken(allowed)
      assert(errorOf(tooLong, "invalid_grant").description.contains("lifetime"))
    }
  }

  test("a WAG can be used only once") {
    for {
      ep     <- endpoint()
      wag    <- issueWag()
      first  <- ep.handle(form(wag))
      second <- ep.handle(form(wag))
    } yield {
      expectToken(first)
      assert(errorOf(second, "invalid_grant").description.contains("jti"))
    }
  }

  // ------------------------------------------------------------------ policy

  test("the AS grants the allowed subset of the asserted scopes") {
    for {
      ep  <- endpoint()
      wag <- issueWag(scopes("tickets:read", "admin"))
      res <- ep.handle(form(wag))
    } yield assertEquals(tokenOf(res).scope, scopes("tickets:read"))
  }

  test("only disallowed scopes give invalid_scope") {
    endpoint()
      .flatMap(ep => issueWag(scopes("admin")).flatMap(w => ep.handle(form(w))))
      .map(r => expectError(r, "invalid_scope"))
  }

  test("a scope request parameter can only narrow the asserted scopes") {
    for {
      ep <- endpoint()
      a  <- issueWag(scopes("tickets:read", "comments:write")).flatMap(w =>
        ep.handle(form(w, "scope" -> "tickets:read"))
      )
      b <- issueWag(scopes("tickets:read")).flatMap(w => ep.handle(form(w, "scope" -> "comments:write")))
    } yield {
      assertEquals(tokenOf(a).scope, scopes("tickets:read"))
      expectError(b, "invalid_scope")
    }
  }

  test("an unknown resource gives invalid_target") {
    endpoint()
      .flatMap(ep => issueWag().flatMap(w => ep.handle(form(w, "resource" -> "https://logs.saas.example/"))))
      .map(r => expectError(r, "invalid_target"))
  }

  test("the AS may require the resource parameter") {
    endpoint(cfg = config.copy(requireResource = true))
      .flatMap(ep => issueWag().flatMap(w => ep.handle(form(w))))
      .map(r => expectError(r, "invalid_target"))
  }

  test("an agent without a mapped claim holds no permission") {
    val wag = wip().issueWag(agentId, asIssuer, claims = Map(ClaimName("roles") -> List("marketing")))
    endpoint().flatMap(ep => wag.flatMap(w => ep.handle(form(w)))).map { r =>
      assert(errorOf(r, "invalid_grant").description.startsWith("AS administrator must act"))
    }
  }

  test("nickname can never be used in a permission rule") {
    assert(PolicyClaimName.either("nickname").isLeft)
    assert(compileErrors("""PolicyClaimName("nickname")""").contains("nickname MUST NOT be used for authorization"))
  }

  test("a registration can cap how many new agents it accepts") {
    val capped = WipRegistrations.unsafe(acmeRegistration.copy(maxAgents = Some(AgentLimit(1))))
    for {
      ep <- endpoint(registrations = capped)
      a  <- wip().issueWag(AgentId("agent/1"), asIssuer, claims = roles).flatMap(w => ep.handle(form(w)))
      b  <- wip().issueWag(AgentId("agent/2"), asIssuer, claims = roles).flatMap(w => ep.handle(form(w)))
      a2 <- wip().issueWag(AgentId("agent/1"), asIssuer, claims = roles).flatMap(w => ep.handle(form(w)))
    } yield {
      expectToken(a)
      expectError(b, "invalid_grant")
      expectToken(a2) // known agents keep working
    }
  }

  // --------------------------------------------------------- shared issuers

  test("WIPs sharing an issuer id are told apart by the tenant claim") {
    val acmeT  = DifferentiatingClaim(ClaimName("tenant"), "acme")
    val globex = RegistrationId("globex")
    val regs   = WipRegistrations.unsafe(
      acmeRegistration.copy(differentiatingClaim = Some(acmeT)),
      WipRegistration(
        globex,
        wipIssuer,
        KeySource.Jwks(jwks(wipKey)),
        Some(DifferentiatingClaim(ClaimName("tenant"), "globex"))
      )
    )
    val globexRules =
      rules ++ Map(
        globex -> List(PermissionRule(PolicyClaimName("roles"), "databases-team", api, scopes("tickets:read")))
      )
    for {
      ep       <- endpoint(registrations = regs, policyRules = globexRules)
      asAcme   <- wip(Some(acmeT)).issueWag(agentId, asIssuer, claims = roles).flatMap(w => ep.handle(form(w)))
      asGlobex <- wip(Some(DifferentiatingClaim(ClaimName("tenant"), "globex")))
        .issueWag(agentId, asIssuer, claims = roles)
        .flatMap(w => ep.handle(form(w)))
      noTenant <- wip().issueWag(agentId, asIssuer, claims = roles).flatMap(w => ep.handle(form(w)))
      unknown  <- wip(Some(DifferentiatingClaim(ClaimName("tenant"), "initech")))
        .issueWag(agentId, asIssuer, claims = roles)
        .flatMap(w => ep.handle(form(w)))
    } yield {
      // Same sub, two registrations: two different agents with different permissions.
      assertEquals(tokenOf(asAcme).scope, scopes("tickets:read", "comments:write"))
      assertEquals(tokenOf(asGlobex).scope, scopes("tickets:read"))
      expectError(noTenant, "invalid_grant")
      expectError(unknown, "invalid_grant")
    }
  }

  // ------------------------------------------------------------ request shape

  test("request errors: wrong grant type, missing assertion, repeated parameters") {
    for {
      ep  <- endpoint()
      wag <- issueWag()
      a   <- ep.handle(Map("grant_type" -> List("client_credentials"), "assertion" -> List(wag.value)))
      b   <- ep.handle(Map("grant_type" -> List(Wag.GrantType)))
      c   <- ep.handle(Map("grant_type" -> List(Wag.GrantType), "assertion" -> List(wag.value, wag.value)))
      d   <- ep.handle(form("not-a-jwt"))
    } yield {
      expectError(a, "unsupported_grant_type")
      expectError(b, "invalid_request")
      expectError(c, "invalid_request")
      expectError(d, "invalid_grant")
    }
  }

  test("client_id is ignored: it carries no meaning for this grant") {
    endpoint()
      .flatMap(ep => issueWag().flatMap(w => ep.handle(form(w, "client_id" -> "whatever"))))
      .map(r => expectToken(r))
  }

  test("an expired WAG within clock skew is recorded but cannot mint a token") {
    val now  = Instant.now()
    val late = craft(claimSet = claims(now.minusSeconds(100)).expirationTime(Date.from(now.minusSeconds(5))).build())
    for {
      ep     <- endpoint()
      first  <- ep.handle(form(late))
      second <- ep.handle(form(late))
    } yield {
      assert(errorOf(first, "invalid_grant").description.contains("expired"))
      assert(errorOf(second, "invalid_grant").description.contains("already used"))
    }
  }

  test("a WAG with an empty scope claim is refused, not given every scope") {
    for {
      ep    <- endpoint()
      empty <- ep.handle(form(craft(claimSet = claims().claim("scope", "").build())))
      blank <- ep.handle(form(craft(claimSet = claims().claim("scope", "  ").build())))
    } yield {
      assert(errorOf(empty, "invalid_grant").description.startsWith("Platform must act"))
      expectError(blank, "invalid_grant")
    }
  }

  test("with no scope claim and no scope parameter, the agent gets what the policy allows") {
    for {
      ep  <- endpoint()
      res <- ep.handle(form(craft()))
    } yield assertEquals(tokenOf(res).scope, scopes("tickets:read", "comments:write"))
  }

  test("an access token does not show up when its response is printed") {
    val response = TokenResponse(valid(AccessToken.either("secret-token")), 60, scopes("tickets:read"))
    assert(!response.toString.contains("secret-token"))
    assert(!IssuedAccessToken(response.accessToken, 60, response.scope).toString.contains("secret-token"))
  }

  test("an unauthorized agent does not use up a registration's maxAgents") {
    val capped = WipRegistrations.unsafe(acmeRegistration.copy(maxAgents = Some(AgentLimit(1))))
    for {
      ep     <- endpoint(registrations = capped)
      denied <- wip()
        .issueWag(AgentId("agent/no-role"), asIssuer, claims = Map(ClaimName("roles") -> List("other")))
        .flatMap(w => ep.handle(form(w)))
      allowed <- wip().issueWag(AgentId("agent/allowed"), asIssuer, claims = roles).flatMap(w => ep.handle(form(w)))
    } yield {
      expectError(denied, "invalid_grant")
      expectToken(allowed)
    }
  }

  test("crit headers, oversized or control-char identifiers, and nbf >= exp are refused") {
    val now = Instant.now()
    for {
      ep      <- endpoint()
      crit    <- ep.handle(form(craft(header = _.criticalParams(Set("exp").asJava))))
      longSub <- ep.handle(form(craft(claimSet = claims(now).subject("a" * 1025).build())))
      wideJti <- ep.handle(form(craft(claimSet = claims(now).jwtID("界" * 683).build())))
      nulJti  <- ep.handle(form(craft(claimSet = claims(now).jwtID("id\u00001").build())))
      badNbf  <- ep.handle(
        form(
          craft(
            claimSet = claims(now)
              .notBeforeTime(Date.from(now.plusSeconds(10)))
              .expirationTime(Date.from(now.plusSeconds(5)))
              .build()
          )
        )
      )
    } yield {
      expectError(crit, "invalid_grant")
      expectError(longSub, "invalid_grant")
      assert(errorOf(wideJti, "invalid_grant").description.contains("UTF-8"))
      expectError(nulJti, "invalid_grant")
      expectError(badNbf, "invalid_grant")
    }
  }

  test("issued JWT access tokens carry typ at+jwt (RFC 9068)") {
    for {
      ep  <- endpoint()
      res <- issueWag().flatMap(w => ep.handle(form(w)))
      jwt = SignedJWT.parse(tokenOf(res).accessToken.value)
    } yield assertEquals(jwt.getHeader.getType.getType, "at+jwt")
  }
}
