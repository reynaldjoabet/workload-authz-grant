package wag.zio.testkit

import com.nimbusds.jose.jwk.ECKey
import zio.test.{TestResult, assertTrue}
import zio.{IO, ULayer, ZIO, ZLayer}

import wag.model.*
import wag.server.AuthorizationServerConfig
import wag.server.policy.PermissionRule
import wag.server.registration.WipRegistrations
import wag.server.token.{OAuthError, TokenResponse}
import wag.testkit.Fixtures.*
import wag.zio.provider.WorkloadIdentityProvider
import wag.zio.server.policy.ClaimMappingPolicy
import wag.zio.server.registration.WipKeyResolver
import wag.zio.server.token.{JwtAccessTokenIssuer, TokenEndpoint}

/** The parts of the example that run in ZIO. */
object ZioFixtures {

  def wip(
      differentiatingClaim: Option[DifferentiatingClaim] = None,
      key: ECKey = wipKey
  ): WorkloadIdentityProvider =
    WorkloadIdentityProvider(wipIssuer, key, differentiatingClaim = differentiatingClaim)

  /** Provided to each test on its own, so no state is shared between tests. */
  def endpoint(
      cfg: AuthorizationServerConfig = config,
      registrations: WipRegistrations = WipRegistrations.unsafe(acmeRegistration),
      policyRules: Map[RegistrationId, List[PermissionRule]] = rules,
      keys: ULayer[WipKeyResolver] = WipKeyResolver.static
  ): ULayer[TokenEndpoint] =
    ZLayer.make[TokenEndpoint](
      TokenEndpoint.inMemory,
      ZLayer.succeed(cfg),
      ZLayer.succeed(registrations),
      keys,
      ClaimMappingPolicy.layer(policyRules),
      JwtAccessTokenIssuer.layer(asKey)
    )

  def handle(form: Map[String, List[String]]): ZIO[TokenEndpoint, OAuthError, TokenResponse] =
    ZIO.serviceWithZIO[TokenEndpoint](_.handle(form))

  /** Issues a WAG with the default roles, and trades it. */
  def trade(
      agent: AgentId = agentId,
      from: WorkloadIdentityProvider = wip(),
      scope: Set[Scope] = Set.empty,
      extra: List[(String, String)] = Nil
  ): ZIO[TokenEndpoint, OAuthError, TokenResponse] =
    issue(from.issueWag(agent, asIssuer, scope, claims = roles)).flatMap(w => handle(form(w, extra*)))

  def issue[E, A](issued: IO[E, A]): ZIO[Any, Nothing, A] =
    issued.mapError(e => IllegalStateException(e.toString)).orDie

  /** Checks the error code, and any words the description must have. */
  def failsWith(result: Either[OAuthError, TokenResponse], code: String, words: String*): TestResult = {
    val found       = result.left.toOption.map(_.error.value)
    val description = result.left.toOption.fold("")(_.description)
    assertTrue(found == Some(code), words.forall(description.contains))
  }
}
