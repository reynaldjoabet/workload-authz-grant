package wag

import com.nimbusds.jose.jwk.Curve
import com.nimbusds.jose.jwk.gen.ECKeyGenerator
import zio.test.{Spec, ZIOSpecDefault, assertTrue}
import zio.{ZIO, ZLayer}

import wag.model.*
import wag.provider.WorkloadIdentityProvider
import wag.server.AuthorizationServerConfig
import wag.server.policy.{ClaimMappingPolicy, PermissionRule}
import wag.server.registration.{KeySource, WipKeyResolver, WipRegistration, WipRegistrations}
import wag.server.token.{JwtAccessTokenIssuer, TokenEndpoint}

/** The ZIO example in README.md. Keep the two in step. */
object ReadmeExampleSpec extends ZIOSpecDefault {

  // Platform side: the Workload Identity Provider
  private val wipKey = ECKeyGenerator(Curve.P_256).keyID("key-2026-10").generate()
  private val wip    = WorkloadIdentityProvider(IssuerId("https://acme.agents.platform.example"), wipKey)

  // Authorization server side
  private val config = AuthorizationServerConfig(
    issuer = IssuerId("https://as.saas.example"),
    tokenEndpoint = HttpsUrl("https://as.saas.example/token")
  )
  // Trust the WIP once. In production use KeySource.IssuerMetadata with WipKeyResolver.http.
  private val acme = WipRegistration(RegistrationId("acme"), wip.issuer, KeySource.Jwks(wip.publicJwks))
  // Agents whose `roles` claim holds "databases-team" may read tickets.
  private val rules = Map(
    acme.id -> List(
      PermissionRule(
        PolicyClaimName("roles"),
        "databases-team",
        ResourceUri("https://api.saas.example/"),
        Set(Scope("tickets:read"))
      )
    )
  )
  private val asKey = ECKeyGenerator(Curve.P_256).keyID("as-1").generate()

  private val authorizationServer = ZLayer.make[TokenEndpoint](
    TokenEndpoint.inMemory,
    WipKeyResolver.static,
    ClaimMappingPolicy.layer(rules),
    JwtAccessTokenIssuer.layer(asKey),
    ZLayer.succeed(config),
    ZLayer.succeed(WipRegistrations.unsafe(acme))
  )

  private val program =
    for {
      // An agent the AS has never heard of asks its WIP for a WAG ...
      wag <- wip.issueWag(
        AgentId("agent/7f3d9as3"),
        audience = config.issuer,
        claims = Map(ClaimName("roles") -> List("databases-team"))
      )
      // ... and trades it for an access token, with no client registration.
      token <- ZIO.serviceWithZIO[TokenEndpoint](
        _.handle(Map("grant_type" -> List(Wag.GrantType), "assertion" -> List(wag.value)))
      )
    } yield token

  def spec: Spec[Any, Any] = test("README example: a new agent gets an access token") {
    program.map(token => assertTrue(token.scope == Set(Scope("tickets:read"))))
  }.provide(authorizationServer)
}
