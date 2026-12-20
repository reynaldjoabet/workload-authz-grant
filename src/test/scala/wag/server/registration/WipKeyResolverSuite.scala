package wag.server.registration

import cats.effect.{IO, Ref}
import cats.syntax.all.*
import com.nimbusds.jose.jwk.JWKSet
import munit.CatsEffectSuite
import org.http4s.client.Client
import org.http4s.dsl.io.*
import org.http4s.{HttpRoutes, Method, Uri}
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*

import wag.model.*
import wag.server.registration.*
import wag.testkit.Fixtures.*
class WipKeyResolverSuite extends CatsEffectSuite {

  private given CanEqual[Method, Method]     = CanEqual.derived
  private given CanEqual[Uri.Path, Uri.Path] = CanEqual.derived

  private val metadataRegistration = acmeRegistration.copy(keySource = KeySource.IssuerMetadata)

  /** A fake WIP that serves RFC 8414 metadata (or only OIDC discovery) and a JWK Set. */
  private def platform(keys: Ref[IO, JWKSet], metadataIssuer: String = wipIssuer.value, oidcOnly: Boolean = false) = {
    val metadata =
      s"""{"issuer":"$metadataIssuer","jwks_uri":"${wipIssuer.value}/jwks","scopes_supported":["openid"]}"""
    Client.fromHttpApp[IO](
      HttpRoutes
        .of[IO] {
          case GET -> Root / ".well-known" / "oauth-authorization-server" if !oidcOnly => Ok(metadata)
          case GET -> Root / ".well-known" / "openid-configuration"                    => Ok(metadata)
          case GET -> Root / "jwks" => keys.get.flatMap(k => Ok(k.toString))
        }
        .orNotFound
    )
  }

  private def endpointWith(client: Client[IO], minRefresh: FiniteDuration = 30.seconds) =
    WipKeyResolver
      .http[IO](client, minRefreshInterval = minRefresh)
      .flatMap(r => endpoint(registrations = WipRegistrations.unsafe(metadataRegistration), keys = r))

  test("metadata URLs follow RFC 8414 section 3 and OIDC Discovery") {
    val withPath = IssuerId.applyUnsafe("https://platform.example/tenants/acme")
    assertEquals(
      WipKeyResolver.rfc8414MetadataUrl(withPath).value: String,
      "https://platform.example/.well-known/oauth-authorization-server/tenants/acme"
    )
    assertEquals(
      WipKeyResolver.rfc8414MetadataUrl(wipIssuer).value: String,
      s"${wipIssuer.value}/.well-known/oauth-authorization-server"
    )
    assertEquals(
      WipKeyResolver.oidcMetadataUrl(withPath).value: String,
      s"${withPath.value}/.well-known/openid-configuration"
    )
    // The URLs are built with `assume`, so check that they really pass the constraint.
    List(withPath, wipIssuer, IssuerId.applyUnsafe("https://platform.example:8443/")).foreach { issuer =>
      assert(HttpsUrl.either(WipKeyResolver.rfc8414MetadataUrl(issuer).value).isRight)
      assert(HttpsUrl.either(WipKeyResolver.oidcMetadataUrl(issuer).value).isRight)
    }
  }

  test("keys are found through issuer metadata and jwks_uri") {
    for {
      keys <- Ref.of[IO, JWKSet](jwks(wipKey))
      ep   <- endpointWith(platform(keys))
      res  <- wip().issueWag(agentId, asIssuer, claims = roles).flatMap(w => ep.handle(form(w)))
    } yield expectToken(res)
  }

  test("OIDC discovery is used when there is no RFC 8414 metadata") {
    for {
      keys <- Ref.of[IO, JWKSet](jwks(wipKey))
      ep   <- endpointWith(platform(keys, oidcOnly = true))
      res  <- wip().issueWag(agentId, asIssuer, claims = roles).flatMap(w => ep.handle(form(w)))
    } yield expectToken(res)
  }

  test("metadata whose issuer differs from the registered one is not used") {
    for {
      keys <- Ref.of[IO, JWKSet](jwks(wipKey))
      ep   <- endpointWith(platform(keys, metadataIssuer = "https://elsewhere.example"))
      res  <- wip().issueWag(agentId, asIssuer, claims = roles).flatMap(w => ep.handle(form(w)))
    } yield assert(errorOf(res, "temporarily_unavailable").description.contains("differs"))
  }

  test("a rotated key is picked up without admin action") {
    val newKey = ecKey("key-2026-11")
    for {
      keys   <- Ref.of[IO, JWKSet](jwks(wipKey))
      ep     <- endpointWith(platform(keys), minRefresh = Duration.Zero)
      before <- wip().issueWag(agentId, asIssuer, claims = roles).flatMap(w => ep.handle(form(w)))
      _      <- keys.set(jwks(newKey)) // the Platform rotates; the AS has the old set cached
      after  <- wip(key = newKey).issueWag(agentId, asIssuer, claims = roles).flatMap(w => ep.handle(form(w)))
    } yield { expectToken(before); expectToken(after) }
  }

  test("an unknown kid does not refetch more often than minRefreshInterval") {
    for {
      keys <- Ref.of[IO, JWKSet](jwks(wipKey))
      ep   <- endpointWith(platform(keys), minRefresh = 1.hour)
      _    <- wip().issueWag(agentId, asIssuer, claims = roles).flatMap(w => ep.handle(form(w)))
      _    <- keys.set(jwks(ecKey("key-2026-11")))
      res  <- wip(key = ecKey("key-2026-11"))
        .issueWag(agentId, asIssuer, claims = roles)
        .flatMap(w => ep.handle(form(w)))
    } yield expectError(res, "invalid_grant")
  }

  test("a weak RSA key in a fetched set is ignored, and the other keys still work") {
    for {
      keys  <- Ref.of[IO, JWKSet](new JWKSet(List(rsaKey("weak", 1024), wipKey.toPublicJWK).asJava))
      mixed <- endpointWith(platform(keys))
      ok    <- wip().issueWag(agentId, asIssuer, claims = roles).flatMap(w => mixed.handle(form(w)))
      _     <- keys.set(new JWKSet(rsaKey("weak", 1024)))
      none  <- endpointWith(platform(keys))
      res   <- wip().issueWag(agentId, asIssuer, claims = roles).flatMap(w => none.handle(form(w)))
    } yield {
      expectToken(ok)
      expectError(res, "temporarily_unavailable")
    }
  }

  test("a response over maxBodyBytes is refused") {
    for {
      keys <- Ref.of[IO, JWKSet](jwks(wipKey))
      res  <- WipKeyResolver
        .http[IO](platform(keys), maxBodyBytes = ByteLimit(10))
        .flatMap(_.keysFor(metadataRegistration))
    } yield assert(res.left.exists(_.contains("too large")))
  }

  private val jwksUrl         = HttpsUrl.applyUnsafe(s"${wipIssuer.value}/jwks")
  private val urlRegistration = acmeRegistration.copy(keySource = KeySource.JwksUrl(jwksUrl))

  /** A JWK Set URL that counts its requests, and answers with `status` (the keys when it is 200). */
  private def countingJwks(
      keys: JWKSet,
      status: Ref[IO, Int],
      count: Ref[IO, Int],
      delay: FiniteDuration = Duration.Zero
  ) =
    Client.fromHttpApp[IO](
      HttpRoutes
        .of[IO] { case GET -> Root / "jwks" =>
          count.update(_ + 1) >> IO.sleep(delay) >> status.get.flatMap {
            case 200   => Ok(keys.toString)
            case other =>
              IO.pure(org.http4s.Response[IO](org.http4s.Status.fromInt(other).getOrElse(InternalServerError)))
          }
        }
        .orNotFound
    )

  test("requests that find the keys out of date share one fetch") {
    for {
      status <- Ref.of[IO, Int](200)
      count  <- Ref.of[IO, Int](0)
      r      <- WipKeyResolver.http[IO](countingJwks(jwks(wipKey), status, count, delay = 50.millis))
      all    <- List.fill(20)(r.keysFor(urlRegistration)).parSequence
      n      <- count.get
    } yield {
      assert(all.forall(_.isRight), all.toString)
      assertEquals(n, 1)
    }
  }

  test("after a failed fetch, the WIP is not asked again before minRefreshInterval") {
    for {
      status <- Ref.of[IO, Int](500)
      count  <- Ref.of[IO, Int](0)
      r      <- WipKeyResolver.http[IO](countingJwks(jwks(wipKey), status, count), minRefreshInterval = 1.hour)
      first  <- r.keysFor(urlRegistration)
      again  <- r.keysFor(urlRegistration)
      n      <- count.get
    } yield {
      assert(first.left.exists(_.contains("500")), first.toString)
      assertEquals(again, first)
      assertEquals(n, 1)
    }
  }

  test("when fetching fails, keys fetched less than maxStale ago are still used") {
    def run(maxStale: FiniteDuration) =
      for {
        status <- Ref.of[IO, Int](200)
        count  <- Ref.of[IO, Int](0)
        r      <- WipKeyResolver.http[IO](
          countingJwks(jwks(wipKey), status, count),
          ttl = Duration.Zero,
          minRefreshInterval = Duration.Zero,
          maxStale = maxStale
        )
        _      <- r.keysFor(urlRegistration)
        _      <- status.set(503)
        result <- r.keysFor(urlRegistration)
        n      <- count.get
      } yield (result, n)
    for {
      (kept, n) <- run(1.hour)
      (lost, _) <- run(Duration.Zero)
    } yield {
      assert(kept.isRight, kept.toString)
      assertEquals(n, 2)
      assert(lost.left.exists(_.contains("503")), lost.toString)
    }
  }

  test("a WIP that does not answer times out") {
    for {
      status <- Ref.of[IO, Int](200)
      count  <- Ref.of[IO, Int](0)
      r <- WipKeyResolver.http[IO](countingJwks(jwks(wipKey), status, count, delay = 1.hour), fetchTimeout = 50.millis)
      result <- r.keysFor(urlRegistration)
    } yield assert(result.left.exists(_.contains("timed out")), result.toString)
  }
}
