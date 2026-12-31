package wag.server.registration

import cats.effect.{IO, Ref}
import cats.syntax.all.*
import com.nimbusds.jose.jwk.JWKSet
import munit.CatsEffectSuite
import org.http4s.client.Client
import org.http4s.dsl.io.*
import org.http4s.{HttpRoutes, Method, Uri}
import org.typelevel.log4cats.LoggerFactory
import org.typelevel.log4cats.testing.TestingLoggerFactory
import org.typelevel.log4cats.testing.TestingLoggerFactory.{Error, Info, LogMessage, Warn}
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*

import wag.model.*
import wag.server.registration.*
import wag.testkit.CatsFixtures.*
import wag.testkit.Fixtures.*

class WipKeyResolverSuite extends CatsEffectSuite {

  private given CanEqual[Method, Method]     = CanEqual.derived
  private given CanEqual[Uri.Path, Uri.Path] = CanEqual.derived

  // Tests that check the log use a factory of their own.
  private given LoggerFactory[IO] = TestingLoggerFactory.atomic[IO]()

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

  private def endpointWith(client: Client[IO], minRefresh: PositiveDuration = PositiveDuration(30, SECONDS)) =
    WipKeyResolver
      .http[IO](client, minRefreshInterval = minRefresh)
      .flatMap(r => endpoint(registrations = WipRegistrations.unsafe(metadataRegistration), keys = r))

  test("metadata URLs follow RFC 8414 section 3 and OIDC Discovery") {
    val withPath = IssuerId("https://platform.example/tenants/acme")
    assertEquals(
      WipKeyDocuments.rfc8414MetadataUrl(withPath).value: String,
      "https://platform.example/.well-known/oauth-authorization-server/tenants/acme"
    )
    assertEquals(
      WipKeyDocuments.rfc8414MetadataUrl(wipIssuer).value: String,
      s"${wipIssuer.value}/.well-known/oauth-authorization-server"
    )
    assertEquals(
      WipKeyDocuments.oidcMetadataUrl(withPath).value: String,
      s"${withPath.value}/.well-known/openid-configuration"
    )
    // The URLs are built with `assume`, so check that they really pass the constraint.
    List(withPath, wipIssuer, IssuerId("https://platform.example:8443/")).foreach { issuer =>
      assert(HttpsUrl.either(WipKeyDocuments.rfc8414MetadataUrl(issuer).value).isRight)
      assert(HttpsUrl.either(WipKeyDocuments.oidcMetadataUrl(issuer).value).isRight)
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

  test("metadata whose issuer differs from the registered one is not used, and the caller is not told why") {
    for {
      keys <- Ref.of[IO, JWKSet](jwks(wipKey))
      ep   <- endpointWith(platform(keys, metadataIssuer = "https://elsewhere.example"))
      res  <- wip().issueWag(agentId, asIssuer, claims = roles).flatMap(w => ep.handle(form(w)))
    } yield {
      val description = errorOf(res, "temporarily_unavailable").description
      assert(!description.contains("elsewhere"), description)
    }
  }

  test("a rotated key is picked up without admin action") {
    val newKey = ecKey("key-2026-11")
    for {
      keys   <- Ref.of[IO, JWKSet](jwks(wipKey))
      ep     <- endpointWith(platform(keys), minRefresh = PositiveDuration(0, SECONDS))
      before <- wip().issueWag(agentId, asIssuer, claims = roles).flatMap(w => ep.handle(form(w)))
      _      <- keys.set(jwks(newKey)) // the Platform rotates; the AS has the old set cached
      after  <- wip(key = newKey).issueWag(agentId, asIssuer, claims = roles).flatMap(w => ep.handle(form(w)))
    } yield { expectToken(before); expectToken(after) }
  }

  test("an unknown kid does not refetch more often than minRefreshInterval") {
    for {
      keys <- Ref.of[IO, JWKSet](jwks(wipKey))
      ep   <- endpointWith(platform(keys), minRefresh = PositiveDuration(1, HOURS))
      _    <- wip().issueWag(agentId, asIssuer, claims = roles).flatMap(w => ep.handle(form(w)))
      _    <- keys.set(jwks(ecKey("key-2026-11")))
      res  <- wip(key = ecKey("key-2026-11"))
        .issueWag(agentId, asIssuer, claims = roles)
        .flatMap(w => ep.handle(form(w)))
    } yield expectError(res, "invalid_grant")
  }

  test("a weak RSA key in a fetched set is ignored, and the other keys still work") {
    for {
      keys  <- Ref.of[IO, JWKSet](JWKSet(List(rsaKey("weak", 1024), wipKey.toPublicJWK).asJava))
      mixed <- endpointWith(platform(keys))
      ok    <- wip().issueWag(agentId, asIssuer, claims = roles).flatMap(w => mixed.handle(form(w)))
      _     <- keys.set(JWKSet(rsaKey("weak", 1024)))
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

  private val jwksUrl         = HttpsUrl("https://acme.agents.platform.example/jwks")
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
      r      <- WipKeyResolver
        .http[IO](countingJwks(jwks(wipKey), status, count), minRefreshInterval = PositiveDuration(1, HOURS))
      first <- r.keysFor(urlRegistration)
      again <- r.keysFor(urlRegistration)
      n     <- count.get
    } yield {
      assert(first.left.exists(_.contains("500")), first.toString)
      assertEquals(again, first)
      assertEquals(n, 1)
    }
  }

  test("when fetching fails, keys fetched less than maxStale ago are still used") {
    def run(maxStale: PositiveDuration) =
      for {
        status <- Ref.of[IO, Int](200)
        count  <- Ref.of[IO, Int](0)
        r      <- WipKeyResolver.http[IO](
          countingJwks(jwks(wipKey), status, count),
          ttl = PositiveDuration(0, SECONDS),
          minRefreshInterval = PositiveDuration(0, SECONDS),
          maxStale = maxStale
        )
        _      <- r.keysFor(urlRegistration)
        _      <- status.set(503)
        result <- r.keysFor(urlRegistration)
        n      <- count.get
      } yield (result, n)
    for {
      (kept, n) <- run(PositiveDuration(1, HOURS))
      (lost, _) <- run(PositiveDuration(0, SECONDS))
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
      r      <- WipKeyResolver.http[IO](
        countingJwks(jwks(wipKey), status, count, delay = 1.hour),
        fetchTimeout = PositiveDuration(50, MILLISECONDS)
      )
      result <- r.keysFor(urlRegistration)
    } yield assert(result.left.exists(_.contains("timed out")), result.toString)
  }

  /** Level, logger and context of each line, and the start of its message. */
  private def summary(logged: Vector[LogMessage]) =
    logged.map(m => (m.level.toString, m.loggerName, m.ctx, m.message.take(40)))

  private val context = Map("registration" -> "acme", "issuer" -> wipIssuer.value)

  test("a failed fetch is logged as an error with no keys left, a warning with some, and recovery as info") {
    val logs = TestingLoggerFactory.atomic[IO]()
    for {
      status <- Ref.of[IO, Int](503)
      count  <- Ref.of[IO, Int](0)
      r      <- WipKeyResolver.http[IO](
        countingJwks(jwks(wipKey), status, count),
        ttl = PositiveDuration(0, SECONDS),
        minRefreshInterval = PositiveDuration(0, SECONDS)
      )(using summon, logs)
      _      <- r.keysFor(urlRegistration) // fails, nothing to fall back on
      _      <- status.set(200)
      _      <- r.keysFor(urlRegistration) // works again
      _      <- r.keysFor(urlRegistration) // works, nothing to log
      _      <- status.set(503)
      _      <- r.keysFor(urlRegistration) // fails, the keys just fetched are used
      logged <- logs.logged
    } yield {
      val name = WipKeyResolver.LoggerName
      assertEquals(
        summary(logged),
        Vector(
          ("Error", name, context, "Fetching the keys of WIP registration ac"),
          ("Info", name, context, "Fetched the keys of WIP registration acm"),
          ("Warn", name, context, "Fetching the keys of WIP registration ac")
        )
      )
      logged match {
        case Vector(e: Error, _: Info, w: Warn) =>
          assert(e.message.contains("no earlier keys are usable") && e.message.contains("returned 503"), e.message)
          assert(w.message.contains("still using the keys fetched at") && w.message.contains("returned 503"), w.message)
        case other => fail(s"unexpected log: $other")
      }
    }
  }

  test("weak keys dropped from a fetched set are logged as a warning") {
    val logs = TestingLoggerFactory.atomic[IO]()
    val set  = JWKSet(List(rsaKey("weak", 1024), wipKey.toPublicJWK).asJava)
    for {
      status <- Ref.of[IO, Int](200)
      count  <- Ref.of[IO, Int](0)
      r      <- WipKeyResolver.http[IO](countingJwks(set, status, count))(using summon, logs)
      keys   <- r.keysFor(urlRegistration)
      logged <- logs.logged
    } yield {
      assert(keys.isRight, keys.toString)
      assertEquals(logged.map(_.level.toString), Vector("Warn"))
      assert(logged.head.message.startsWith("Ignored 1 RSA key(s) under 2048 bits"), logged.head.message)
      assertEquals(logged.head.ctx, context)
    }
  }
}
