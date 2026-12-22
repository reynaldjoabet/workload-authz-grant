package wag.testkit

import cats.effect.IO
import com.nimbusds.jose.jwk.ECKey
import munit.Assertions.*

import wag.model.*
import wag.provider.*
import wag.server.*
import wag.server.policy.*
import wag.server.registration.*
import wag.server.token.*
import wag.testkit.Fixtures.*

/** The parts of the example that run in cats-effect, and munit checks of a token response. */
object CatsFixtures {

  def wip(
      differentiatingClaim: Option[DifferentiatingClaim] = None,
      key: ECKey = wipKey
  ): WorkloadIdentityProvider[IO] =
    WorkloadIdentityProvider[IO](wipIssuer, key, differentiatingClaim = differentiatingClaim)

  def endpoint(
      cfg: AuthorizationServerConfig = config,
      registrations: WipRegistrations = WipRegistrations.unsafe(acmeRegistration),
      policyRules: Map[RegistrationId, List[PermissionRule]] = rules,
      keys: WipKeyResolver[IO] = WipKeyResolver.static[IO]
  ): IO[TokenEndpoint[IO]] =
    TokenEndpoint.inMemory[IO](
      cfg,
      registrations,
      keys,
      ClaimMappingPolicy[IO](policyRules),
      JwtAccessTokenIssuer[IO](cfg, asKey)
    )

  def expectError(result: Either[OAuthError, TokenResponse], code: String): Unit = {
    val _ = errorOf(result, code)
  }

  def expectToken(result: Either[OAuthError, TokenResponse]): Unit = {
    val _ = tokenOf(result)
  }

  def errorOf(result: Either[OAuthError, TokenResponse], code: String): OAuthError =
    result match {
      case Left(e)  => assertEquals(e.error.value, code, e.description); e
      case Right(t) => fail(s"expected $code, got a token with scope ${t.scope}")
    }

  def tokenOf(result: Either[OAuthError, TokenResponse]): TokenResponse =
    result match {
      case Right(t) => t
      case Left(e)  => fail(s"expected a token, got ${e.error.value}: ${e.description}")
    }
}
