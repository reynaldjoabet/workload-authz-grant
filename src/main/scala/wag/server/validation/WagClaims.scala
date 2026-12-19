package wag.server.validation

import com.nimbusds.jwt.JWTClaimsSet
import java.time.Instant
import scala.jdk.CollectionConverters.*

import wag.model.*
import wag.server.agent.AgentKey
import wag.server.registration.WipRegistration

/** The checked contents of a WAG.
  *
  * @param scope
  *   the scopes the WIP asserts, or None if the WAG has no `scope` claim
  */
final case class WagClaims(
    issuer: IssuerId,
    subject: AgentId,
    audience: String,
    expiresAt: Instant,
    issuedAt: Instant,
    jwtId: JwtId,
    scope: Option[Set[ScopeToken]],
    nickname: Option[Nickname],
    private val raw: JWTClaimsSet
) {

  /** A claim for authorization policy. [[PolicyClaimName]] cannot name `nickname`, which MUST NOT be used in
    * authorization decisions (section 10).
    */
  def policyClaim(name: PolicyClaimName): Option[AnyRef] = Option(raw.getClaim(name.value))

  /** A string or string-array claim as a set, e.g. `roles`. */
  def stringValues(name: PolicyClaimName): Set[String] =
    policyClaim(name) match {
      case Some(s: String)                 => Set(s)
      case Some(values: java.util.List[?]) => values.asScala.collect { case s: String => s }.toSet
      case _                               => Set.empty
    }
}

/** A WAG that passed every check, with the registration it matched. */
final case class ValidatedWag(registration: WipRegistration, agent: AgentKey, claims: WagClaims)
