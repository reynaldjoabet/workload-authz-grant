package wag.provider

import cats.effect.IO
import com.nimbusds.jose.crypto.ECDSAVerifier
import com.nimbusds.jwt.SignedJWT
import io.github.iltotore.iron.*
import java.time.Instant
import munit.CatsEffectSuite
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*

import wag.Wag
import wag.model.*
import wag.provider.*
import wag.server.*
import wag.server.agent.*
import wag.server.policy.*
import wag.server.registration.*
import wag.server.token.*
import wag.server.validation.*
import wag.testkit.Fixtures.*
class WorkloadIdentityProviderSuite extends CatsEffectSuite {

  test("an issued WAG has the header and claims of section 5.1") {
    wip(Some(DifferentiatingClaim(ClaimName("tenant"), "acme")))
      .issueWag(
        agentId,
        asIssuer,
        scopes("tickets:read", "comments:write"),
        Some(Nickname("Database Migration helper")),
        roles
      )
      .map { s =>
        val jwt = SignedJWT.parse(s)
        val h   = jwt.getHeader
        val c   = jwt.getJWTClaimsSet
        assertEquals(h.getType.getType, Wag.JwtType)
        assertEquals(h.getAlgorithm.getName, "ES256")
        assertEquals(h.getKeyID, "key-2026-10")
        assert(jwt.verify(new ECDSAVerifier(wipKey.toPublicJWK)))
        assertEquals(c.getIssuer, wipIssuer.value)
        assertEquals(c.getSubject, agentId.value)
        assertEquals(c.getAudience.asScala.toList, List(asIssuer.value))
        assertEquals(c.getStringClaim("scope"), "comments:write tickets:read")
        assertEquals(c.getStringClaim("nickname"), "Database Migration helper")
        assertEquals(c.getStringClaim("tenant"), "acme")
        assertEquals(c.getStringListClaim("roles").asScala.toList, List("databases-team"))
        assert(c.getJWTID.nonEmpty)
        assertEquals(c.getExpirationTime.getTime - c.getIssueTime.getTime, 300000L)
      }
  }

  test("each WAG gets a fresh jti") {
    for {
      a <- wip().issueWag(agentId, asIssuer)
      b <- wip().issueWag(agentId, asIssuer)
    } yield assertNotEquals(SignedJWT.parse(a).getJWTClaimsSet.getJWTID, SignedJWT.parse(b).getJWTClaimsSet.getJWTID)
  }

  test("nickname is kept to 64 characters by its type") {
    assert(
      compileErrors("Nickname(\"xxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxx\")").nonEmpty
    ) // 65
    wip().issueWag(agentId, asIssuer, nickname = Some(Nickname.truncate("x" * 100))).map { s =>
      assertEquals(SignedJWT.parse(s).getJWTClaimsSet.getStringClaim("nickname").length, 64)
    }
  }

  test("extra claims cannot override the claims the profile defines") {
    interceptIO[IllegalArgumentException](
      wip().issueWag(agentId, asIssuer, claims = Map(ClaimName("sub") -> "agent/other"))
    )
  }

  private def issueUntil(notAfter: Instant): IO[Instant] =
    wip()
      .issueWag(agentId, asIssuer, notAfter = Some(notAfter))
      .map(s => SignedJWT.parse(s).getJWTClaimsSet.getExpirationTime.toInstant)

  test("notAfter shortens a WAG that would outlive it") {
    for {
      now <- IO.realTimeInstant
      limit = now.plusSeconds(30)
      exp <- issueUntil(limit)
    } yield assertEquals(exp.getEpochSecond, limit.getEpochSecond)
  }

  test("notAfter never extends the provider's lifetime") {
    for {
      now <- IO.realTimeInstant
      exp <- issueUntil(now.plusSeconds(3600))
    } yield assert(exp.isBefore(now.plusSeconds(330)), s"exp $exp")
  }

  test("a notAfter that has been reached is refused") {
    List(0.seconds, 10.seconds).foldLeft(IO.unit) { (done, ago) =>
      done *> IO.realTimeInstant.flatMap { now =>
        interceptIO[IllegalArgumentException](issueUntil(now.minusMillis(ago.toMillis))).void
      }
    }
  }

  test("only public keys are published") {
    val published = wip().publicJwks.getKeys.asScala.toList
    assertEquals(published.size, 1)
    assert(published.forall(!_.isPrivate))
  }
}
