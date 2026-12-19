package wag

import cats.effect.IO
import com.nimbusds.jose.jwk.Curve
import com.nimbusds.jose.jwk.gen.ECKeyGenerator
import io.github.iltotore.iron.*
import munit.CatsEffectSuite
import wag.model.*
import wag.provider.WorkloadIdentityProvider
import wag.server.AuthorizationServerConfig
import wag.server.policy.{ClaimMappingPolicy, PermissionRule}
import wag.server.registration.{KeySource, WipKeyResolver, WipRegistration, WipRegistrations}
import wag.server.token.{JwtAccessTokenIssuer, OAuthError, TokenEndpoint, TokenResponse}

/** The example in README.md. Keep the two in step. */
class ReadmeExampleSuite extends CatsEffectSuite {

  test("README example: a new agent gets an access token") {
    // --- Platform side: the Workload Identity Provider ---------------------------------
    val wipKey = new ECKeyGenerator(Curve.P_256).keyID("key-2026-10").generate()
    val wip    = new WorkloadIdentityProvider[IO](
      IssuerId.applyUnsafe("https://acme.agents.platform.example"),
      wipKey
    )

    // --- Authorization server side -----------------------------------------------------
    val config = AuthorizationServerConfig(
      issuer = IssuerId.applyUnsafe("https://as.saas.example"),
      tokenEndpoint = HttpsUrl.applyUnsafe("https://as.saas.example/token")
    )
    // Trust the WIP once. In production use KeySource.IssuerMetadata with WipKeyResolver.http.
    val acme = WipRegistration(RegistrationId("acme"), wip.issuer, KeySource.Jwks(wip.publicJwks))
    // Agents whose `roles` claim holds "databases-team" may read tickets.
    val policy = new ClaimMappingPolicy[IO](
      Map(
        acme.id -> List(
          PermissionRule(
            PolicyClaimName("roles"),
            "databases-team",
            ResourceUri.applyUnsafe("https://api.saas.example/"),
            Set(ScopeToken("tickets:read"))
          )
        )
      )
    )
    val asKey = new ECKeyGenerator(Curve.P_256).keyID("as-1").generate()

    val program: IO[Either[OAuthError, TokenResponse]] =
      for {
        endpoint <- TokenEndpoint.inMemory[IO](
          config,
          WipRegistrations.unsafe(acme),
          WipKeyResolver.static[IO],
          policy,
          new JwtAccessTokenIssuer[IO](config, asKey)
        )
        // An agent the AS has never heard of asks its WIP for a WAG ...
        wag <- wip.issueWag(
          AgentId("agent/7f3d9as3"),
          audience = config.issuer,
          claims = Map(ClaimName("roles") -> List("databases-team"))
        )
        // ... and trades it for an access token, with no client registration.
        result <- endpoint.handle(Map("grant_type" -> List(Wag.GrantType), "assertion" -> List(wag)))
      } yield result

    program.map {
      case Right(token) => assertEquals(token.scope, Set(ScopeToken("tickets:read")))
      case Left(error)  => fail(s"${error.error.value}: ${error.description}")
    }
  }
}
