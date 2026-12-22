package wag.zio.provider

import com.nimbusds.jose.crypto.ECDSAVerifier
import com.nimbusds.jwt.SignedJWT
import java.time.Instant
import scala.jdk.CollectionConverters.*
import zio.test.{Spec, TestClock, ZIOSpecDefault, assertTrue}
import zio.{IO, durationInt}

import wag.Wag
import wag.model.*
import wag.provider.WagIssuanceError
import wag.testkit.Fixtures.*
import wag.zio.testkit.ZioFixtures.*

object WorkloadIdentityProviderSpec extends ZIOSpecDefault {

  private val now = Instant.parse("2026-12-22T10:00:00.500Z")

  private def issueUntil(notAfter: Instant): IO[WagIssuanceError, Instant] =
    wip()
      .issueWag(agentId, asIssuer, notAfter = Some(notAfter))
      .map(s => SignedJWT.parse(s.value).getJWTClaimsSet.getExpirationTime.toInstant)

  def spec: Spec[Any, Any] = suite("WorkloadIdentityProvider")(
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
          val jwt = SignedJWT.parse(s.value)
          val h   = jwt.getHeader
          val c   = jwt.getJWTClaimsSet
          assertTrue(
            h.getType.getType == Wag.JwtType,
            h.getAlgorithm.getName == "ES256",
            h.getKeyID == "key-2026-10",
            jwt.verify(ECDSAVerifier(wipKey.toPublicJWK)),
            c.getIssuer == wipIssuer.value,
            c.getSubject == agentId.value,
            c.getAudience.asScala.toList == List(asIssuer.value),
            c.getStringClaim("scope") == "comments:write tickets:read",
            c.getStringClaim("nickname") == "Database Migration helper",
            c.getStringClaim("tenant") == "acme",
            c.getStringListClaim("roles").asScala.toList == List("databases-team"),
            c.getJWTID.nonEmpty,
            c.getExpirationTime.getTime - c.getIssueTime.getTime == 60000L
          )
        }
    },
    test("each WAG gets a fresh jti") {
      for {
        a <- wip().issueWag(agentId, asIssuer)
        b <- wip().issueWag(agentId, asIssuer)
      } yield assertTrue(
        SignedJWT.parse(a.value).getJWTClaimsSet.getJWTID != SignedJWT.parse(b.value).getJWTClaimsSet.getJWTID
      )
    },
    test("extra claims cannot override the claims the profile defines") {
      wip().issueWag(agentId, asIssuer, claims = Map(ClaimName("sub") -> "agent/other")).either.map { r =>
        assertTrue(r.left.toOption.contains(WagIssuanceError.ReservedClaims(Set("sub"))))
      }
    },
    test("notAfter shortens a WAG that would outlive it, and never extends one") {
      for {
        _       <- TestClock.setTime(now)
        sooner  <- issueUntil(now.plusSeconds(30))
        longest <- issueUntil(now.plusSeconds(3600))
      } yield assertTrue(
        sooner.getEpochSecond == now.plusSeconds(30).getEpochSecond,
        longest.getEpochSecond == now.plusSeconds(60).getEpochSecond
      )
    },
    test("a notAfter that has been reached is refused") {
      for {
        _    <- TestClock.setTime(now)
        same <- issueUntil(now).either
        _    <- TestClock.adjust(10.seconds)
        past <- issueUntil(now).either
      } yield {
        val refused = Left(WagIssuanceError.NoTimeLeft(now))
        assertTrue(same.left.toOption == refused.left.toOption, past.left.toOption == refused.left.toOption)
      }
    },
    test("only public keys are published") {
      val published = wip().publicJwks.getKeys.asScala.toList
      assertTrue(published.size == 1, published.forall(!_.isPrivate))
    }
  )
}
