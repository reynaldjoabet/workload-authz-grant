package wag.authlete.model

import com.authlete.common.dto.{IntrospectionResponse, Service, TokenResponse}
import com.authlete.common.util.Utils
import zio.test.{Spec, ZIOSpecDefault, assertTrue}

import wag.authlete.StubAuthleteClient
import wag.model.{AgentId, ClaimName, IssuerId, Nickname}

/** The Scala types against Authlete's own classes, which know the JSON names. */
object WagModelsSpec extends ZIOSpecDefault {

  private val issuer   = IssuerId("https://acme.agents.platform.example")
  private val workload = Workload(
    issuer,
    Some(TenantId("acme")),
    AgentId("agent/7f3d9as3"),
    Some(Nickname("Database Migration helper"))
  )

  private def token(json: String)         = WagTokenResponse.from(Utils.fromJson(json, classOf[TokenResponse]))
  private def introspection(json: String) = WorkloadAccess.from(Utils.fromJson(json, classOf[IntrospectionResponse]))

  private val workloadJson =
    """"workload":{"provider":"https://acme.agents.platform.example","tenant":"acme",
      |"identifier":"agent/7f3d9as3","nickname":"Database Migration helper"}""".stripMargin

  def spec: Spec[Any, Any] = suite("WAG models")(
    test("the service settings survive Authlete's JSON") {
      val settings = WagServiceConfig(
        supported = true,
        List(WorkloadIdentityProvider(issuer, Some(ClaimName("tenant"))), WorkloadIdentityProvider(issuer)),
        resourceOptional = true
      )
      val read = Utils.fromJson(Utils.toJson(settings.applyTo(Service())), classOf[Service])
      assertTrue(WagServiceConfig.from(read) == Right(settings))
    },
    test("a new service has WAG off, no providers, and requires nothing special") {
      assertTrue(WagServiceConfig.from(Service()) == Right(WagServiceConfig(supported = false, Nil)))
    },
    test("a provider that isn't an https issuer is an error") {
      val service = Utils.fromJson("""{"workloadIdentityProviders":[{"identifier":"ftp://x"}]}""", classOf[Service])
      assertTrue(WagServiceConfig.from(service).isLeft)
    },
    test("a token response has the workload if a WAG was used") {
      assertTrue(
        token(StubAuthleteClient.WagAccepted) == Some(Right(WagTokenResponse(workload))),
        token("""{"action":"JWT_BEARER"}""").isEmpty,
        token("""{"wagUsed":true}""").exists(_.isLeft)
      )
    },
    test("an introspection response has the workload, and the claims the WAG had") {
      val all  = introspection(s"""{$workloadJson,"roles":["dba"],"groups":["eng"],"entitlements":["tickets"]}""")
      val none = introspection(s"{$workloadJson}")
      assertTrue(
        all == Some(Right(WorkloadAccess(workload, Some(List("dba")), Some(List("eng")), Some(List("tickets"))))),
        none == Some(Right(WorkloadAccess(workload, None, None, None))),
        introspection("""{"subject":"user-1"}""").isEmpty
      )
    }
  )
}
