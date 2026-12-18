package wag.provider

import cats.effect.{Clock, Sync}
import cats.syntax.all.*
import com.nimbusds.jose.crypto.ECDSASigner
import com.nimbusds.jose.crypto.impl.ECDSA
import com.nimbusds.jose.jwk.{ECKey, JWKSet}
import com.nimbusds.jose.{JOSEObjectType, JWSHeader}
import com.nimbusds.jwt.{JWTClaimsSet, SignedJWT}
import io.circe.Json
import java.util.{Date, UUID}
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*

import wag.Wag
import wag.model.*

/** An extra claim about the Agent, e.g. `roles`. */
type ClaimValue = String | List[String]

/** The Platform side: the Workload Identity Provider that issues WAGs (section 5.1).
  *
  * How an Agent asks for a WAG is out of scope for the draft. This class only mints them; put it behind whatever the
  * Platform uses, e.g. RFC 8693 token exchange with `requested_token_type` = [[Wag.TokenTypeUri]].
  *
  * @param differentiatingClaim
  *   when several WIPs share one issuer id, the claim that tells them apart (section 6.3)
  */
final class WorkloadIdentityProvider[F[_]: Sync](
    val issuer: IssuerId,
    signingKey: ECKey,
    lifetime: FiniteDuration = 5.minutes,
    differentiatingClaim: Option[DifferentiatingClaim] = None
) {

  private val signer = new ECDSASigner(signingKey)
  private val header =
    new JWSHeader.Builder(ECDSA.resolveAlgorithm(signingKey.getCurve))
      .`type`(new JOSEObjectType(Wag.MediaType))
      .keyID(signingKey.getKeyID)
      .build()

  /** The public keys, to publish at the JWK Set URL or `jwks_uri`. */
  def publicJwks: JWKSet = new JWKSet(signingKey.toPublicJWK)

  /** Issuer metadata for authorization servers that use [[KeySource.IssuerMetadata]]. */
  def metadata(jwksUri: HttpsUrl): Json =
    Json.obj("issuer" -> Json.fromString(issuer.value), "jwks_uri" -> Json.fromString(jwksUri.value))

  /** A WAG naming `agent`, for the AS whose issuer id is `audience`. */
  def mint(
      agent: AgentId,
      audience: IssuerId,
      scope: Set[ScopeToken] = Set.empty,
      nickname: Option[Nickname] = None,
      claims: Map[ClaimName, ClaimValue] = Map.empty
  ): F[String] = {
    val reserved = Wag.ReservedClaims ++ differentiatingClaim.map(_.claim.value)
    val clash    = claims.keySet.map(c => c.value: String).intersect(reserved)
    if (clash.nonEmpty)
      Sync[F].raiseError(new IllegalArgumentException(s"claims reuse reserved names: ${clash.mkString(", ")}"))
    else
      Clock[F].realTimeInstant.flatMap { now =>
        Sync[F].delay {
          val base = new JWTClaimsSet.Builder()
            .issuer(issuer.value)
            .subject(agent.value)
            .audience(audience.value)
            .issueTime(Date.from(now))
            .expirationTime(Date.from(now.plusMillis(lifetime.toMillis)))
            .jwtID(UUID.randomUUID().toString)
          val withScope  = if (scope.isEmpty) base else base.claim("scope", ScopeToken.render(scope))
          val withNick   = nickname.fold(withScope)(n => withScope.claim("nickname", n.value))
          val withTenant = differentiatingClaim.fold(withNick)(t => withNick.claim(t.claim.value, t.value))
          val all        = claims.foldLeft(withTenant) { case (b, (name, value)) =>
            value match {
              case s: String                  => b.claim(name.value, s)
              case l: List[String] @unchecked => b.claim(name.value, l.asJava)
            }
          }
          val jwt = new SignedJWT(header, all.build())
          jwt.sign(signer)
          jwt.serialize()
        }
      }
  }
}
