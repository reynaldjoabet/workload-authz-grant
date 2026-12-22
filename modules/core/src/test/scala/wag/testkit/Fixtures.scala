package wag.testkit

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
import scala.jdk.CollectionConverters.*

import wag.Wag
import wag.model.*
import wag.provider.*
import wag.server.*
import wag.server.policy.*
import wag.server.registration.*

/** The draft's running example: an Acme agent platform and a SaaS ticket tracker. For the tests of every module. */
object Fixtures {

  val asIssuer: IssuerId                = IssuerId("https://as.saas.example")
  val tokenEndpointUrl: HttpsUrl        = HttpsUrl("https://as.saas.example/token")
  val wipIssuer: IssuerId               = IssuerId("https://acme.agents.platform.example")
  val api: ResourceUri                  = ResourceUri("https://api.saas.example/")
  val apiUrl: String                    = api
  val agentId: AgentId                  = AgentId("agent/7f3d9as3")
  val acme: RegistrationId              = RegistrationId("acme")
  val config: AuthorizationServerConfig = AuthorizationServerConfig(asIssuer, tokenEndpointUrl)
  val asKey: ECKey                      = ecKey("as-1")
  val wipKey: ECKey                     = ecKey("key-2026-10")
  val roles: Map[ClaimName, ClaimValue] = Map(ClaimName("roles") -> List("databases-team"))

  // Inline, so each literal reaches Scope's apply and is checked while compiling.
  inline def scopes(inline a: String): Set[Scope]                   = Set(Scope(a))
  inline def scopes(inline a: String, inline b: String): Set[Scope] = Set(Scope(a), Scope(b))

  /** For values that are not literals. */
  def valid[A](result: Either[String, A]): A = result.fold(e => throw AssertionError(e), identity)

  def ecKey(kid: String): ECKey = ECKeyGenerator(Curve.P_256).keyID(kid).generate()

  def jwks(key: JWK): VerificationKeys = valid(VerificationKeys.either(JWKSet(key.toPublicJWK)))

  /** Any size, including ones the JWT library's own generator refuses. */
  def rsaKey(kid: String, bits: Int): RSAKey = {
    val gen = KeyPairGenerator.getInstance("RSA")
    gen.initialize(bits)
    gen.generateKeyPair().getPublic match {
      case k: RSAPublicKey => RSAKey.Builder(k).keyID(kid).build()
      case other           => throw AssertionError(s"not an RSA key: $other")
    }
  }

  val acmeRegistration: WipRegistration = WipRegistration(acme, wipIssuer, KeySource.Jwks(jwks(wipKey)))

  val rules: Map[RegistrationId, List[PermissionRule]] =
    Map(
      acme -> List(
        PermissionRule(PolicyClaimName("roles"), "databases-team", api, scopes("tickets:read", "comments:write"))
      )
    )

  def form(assertion: Assertion, extra: (String, String)*): Map[String, List[String]] =
    form(assertion.value, extra*)

  def form(assertion: String, extra: (String, String)*): Map[String, List[String]] =
    (List("grant_type" -> Wag.GrantType, "assertion" -> assertion) ++ extra).groupMap(_._1)(_._2)

  /** A valid WAG's claims, to tweak in negative tests. */
  def claims(now: Instant = Instant.now()): JWTClaimsSet.Builder =
    JWTClaimsSet
      .Builder()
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
    val base  = JWSHeader.Builder(JWSAlgorithm.ES256).keyID(key.getKeyID)
    val typed = typ.fold(base)(t => base.`type`(JOSEObjectType(t)))
    val jwt   = SignedJWT(header(typed).build(), claimSet)
    jwt.sign(ECDSASigner(key))
    jwt.serialize()
  }
}
