package wag.testkit

import cats.effect.IO
import com.nimbusds.jose.crypto.ECDSASigner
import com.nimbusds.jose.jwk.gen.ECKeyGenerator
import com.nimbusds.jose.jwk.{Curve, ECKey, JWK, JWKSet, RSAKey}
import com.nimbusds.jose.{JOSEObjectType, JWSAlgorithm, JWSHeader}
import com.nimbusds.jwt.{JWTClaimsSet, SignedJWT}
import io.github.iltotore.iron.*
import java.security.KeyPairGenerator
import java.security.interfaces.RSAPublicKey
import java.time.Instant
import java.util.{Date, UUID}
import munit.Assertions.*
import scala.jdk.CollectionConverters.*

import wag.Wag
import wag.model.*
import wag.provider.*
import wag.server.*
import wag.server.policy.*
import wag.server.registration.*
import wag.server.token.*

/** The draft's running example: an Acme agent platform and a SaaS ticket tracker. */
object Fixtures {

  // Literals of constraints iron can check while compiling are refined at compile time; the
  // URL constraints run java.net.URI, so those are refined at run time.
  val asIssuer: IssuerId                = IssuerId.applyUnsafe("https://as.saas.example")
  val tokenEndpointUrl: HttpsUrl        = HttpsUrl.applyUnsafe("https://as.saas.example/token")
  val wipIssuer: IssuerId               = IssuerId.applyUnsafe("https://acme.agents.platform.example")
  val apiUrl                            = "https://api.saas.example/"
  val api: ResourceUri                  = ResourceUri.applyUnsafe(apiUrl)
  val agentId: AgentId                  = AgentId("agent/7f3d9as3")
  val acme: RegistrationId              = RegistrationId("acme")
  val config: AuthorizationServerConfig = AuthorizationServerConfig(asIssuer, tokenEndpointUrl)
  val asKey: ECKey                      = ecKey("as-1")
  val wipKey: ECKey                     = ecKey("key-2026-10")
  val roles: Map[ClaimName, ClaimValue] = Map(ClaimName("roles") -> List("databases-team"))

  // Inline, so each literal reaches Scope's apply and is checked while compiling.
  inline def scopes(inline a: String): Set[Scope]                   = Set(Scope(a))
  inline def scopes(inline a: String, inline b: String): Set[Scope] = Set(Scope(a), Scope(b))

  def ecKey(kid: String): ECKey = new ECKeyGenerator(Curve.P_256).keyID(kid).generate()

  def jwks(key: JWK): VerificationKeys = VerificationKeys.applyUnsafe(new JWKSet(key.toPublicJWK))

  /** Any size, including ones the JWT library's own generator refuses. */
  def rsaKey(kid: String, bits: Int): RSAKey = {
    val gen = KeyPairGenerator.getInstance("RSA")
    gen.initialize(bits)
    gen.generateKeyPair().getPublic match {
      case k: RSAPublicKey => new RSAKey.Builder(k).keyID(kid).build()
      case other           => fail(s"not an RSA key: $other")
    }
  }

  val acmeRegistration: WipRegistration = WipRegistration(acme, wipIssuer, KeySource.Jwks(jwks(wipKey)))

  val rules: Map[RegistrationId, List[PermissionRule]] =
    Map(
      acme -> List(
        PermissionRule(PolicyClaimName("roles"), "databases-team", api, scopes("tickets:read", "comments:write"))
      )
    )

  def wip(
      differentiatingClaim: Option[DifferentiatingClaim] = None,
      key: ECKey = wipKey
  ): WorkloadIdentityProvider[IO] =
    new WorkloadIdentityProvider[IO](wipIssuer, key, differentiatingClaim = differentiatingClaim)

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
      new ClaimMappingPolicy[IO](policyRules),
      new JwtAccessTokenIssuer[IO](cfg, asKey)
    )

  def form(assertion: String, extra: (String, String)*): Map[String, List[String]] =
    (List("grant_type" -> Wag.GrantType, "assertion" -> assertion) ++ extra).groupMap(_._1)(_._2)

  /** A valid WAG's claims, to tweak in negative tests. */
  def claims(now: Instant = Instant.now()): JWTClaimsSet.Builder =
    new JWTClaimsSet.Builder()
      .issuer(wipIssuer.value)
      .subject(agentId.value)
      .audience(asIssuer.value)
      .issueTime(Date.from(now))
      .expirationTime(Date.from(now.plusSeconds(300)))
      .jwtID(UUID.randomUUID().toString)
      .claim("roles", List("databases-team").asJava)

  /** A hand-built JWT, for assertions the WIP class would never produce. */
  def craft(
      key: ECKey = wipKey,
      claimSet: JWTClaimsSet = claims().build(),
      typ: Option[String] = Some(Wag.JwtType),
      header: JWSHeader.Builder => JWSHeader.Builder = identity
  ): String = {
    val base  = new JWSHeader.Builder(JWSAlgorithm.ES256).keyID(key.getKeyID)
    val typed = typ.fold(base)(t => base.`type`(new JOSEObjectType(t)))
    val jwt   = new SignedJWT(header(typed).build(), claimSet)
    jwt.sign(new ECDSASigner(key))
    jwt.serialize()
  }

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
