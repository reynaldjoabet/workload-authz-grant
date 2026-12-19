package wag.server.registration

import cats.effect.{IO, Ref}
import com.nimbusds.jose.jwk.JWKSet
import io.circe.Json
import munit.CatsEffectSuite
import org.http4s.circe.*
import org.http4s.client.Client
import org.http4s.dsl.io.*
import org.http4s.{HttpRoutes, Method, Uri}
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
class WipKeyResolverSuite extends CatsEffectSuite {

  private given CanEqual[Method, Method]     = CanEqual.derived
  private given CanEqual[Uri.Path, Uri.Path] = CanEqual.derived

  private val metadataRegistration = acmeRegistration.copy(keySource = KeySource.IssuerMetadata)

  /** A fake WIP that serves RFC 8414 metadata (or only OIDC discovery) and a JWK Set. */
  private def platform(keys: Ref[IO, JWKSet], metadataIssuer: String = wipIssuer.value, oidcOnly: Boolean = false) = {
    val metadata = Json.obj(
      "issuer"   -> Json.fromString(metadataIssuer),
      "jwks_uri" -> Json.fromString(s"${wipIssuer.value}/jwks")
    )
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
        .http[IO](platform(keys), maxBodyBytes = ByteLimit.applyUnsafe(10))
        .flatMap(_.keysFor(metadataRegistration))
    } yield assert(res.left.exists(_.contains("too large")))
  }
}
