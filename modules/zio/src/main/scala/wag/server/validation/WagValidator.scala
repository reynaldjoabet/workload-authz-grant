package wag.server.validation

import zio.{Clock, IO, URLayer, ZIO, ZLayer}

import wag.model.Assertion
import wag.server.AuthorizationServerConfig
import wag.server.agent.{AgentDirectory, AgentKey, AgentRecord}
import wag.server.registration.{WipKeyResolver, WipRegistrations}

/** Checks a WAG the way an AS must (section 5.1 and section 6.1). */
final class WagValidator(
    config: AuthorizationServerConfig,
    registrations: WipRegistrations,
    keys: WipKeyResolver,
    replay: ReplayGuard,
    agents: AgentDirectory
) {

  private val checks = WagChecks(config, registrations)

  /** [[authenticate]], then [[admit]]: every check of section 5.1 and section 6.1. */
  def validate(assertion: Assertion): IO[WagError, ValidatedWag] =
    authenticate(assertion).tap(admit)

  /** Everything but the Agent directory: the signature, the claims and single use of the `jti`.
    *
    * The time is read after the keys are found, which may take a fetch: a WAG that expires meanwhile is refused.
    */
  def authenticate(assertion: Assertion): IO[WagError, ValidatedWag] =
    verifySignature(assertion).flatMap(acceptClaims)

  /** The first half of [[authenticate]]. It may wait for a key fetch, and it changes nothing: the same assertion can be
    * checked again.
    */
  private[wag] def verifySignature(assertion: Assertion): IO[WagError, SignatureVerifiedWag] =
    for {
      unverified <- ZIO.fromEither(checks.beforeSignature(assertion))
      _          <- checkSignature(unverified)
    } yield SignatureVerifiedWag(unverified)

  /** The second half of [[authenticate]]: the claims, and single use of the `jti`, which it uses up. */
  private[wag] def acceptClaims(verified: SignatureVerifiedWag): IO[WagError, ValidatedWag] = {
    val reg = verified.wag.registration
    for {
      now    <- Clock.instant
      claims <- ZIO.fromEither(checks.checkClaims(verified.wag, now))
      _      <- ZIO
        .fail(WagError.Replayed)
        .unlessZIO(replay.firstUse(reg.id, claims.jwtId, checks.acceptedUntil(claims), now))
    } yield ValidatedWag(reg, AgentKey(reg.id, claims.subject), claims)
  }

  /** Records the Agent, or refuses it if its registration accepts no more new Agents (section 10).
    *
    * The token endpoint calls this only once policy has granted the Agent something, so that Agents with no permission
    * here do not use up the registration's `maxAgents`.
    */
  def admit(wag: ValidatedWag): IO[WagError, AgentRecord] =
    Clock.instant.flatMap { now =>
      agents
        .accept(wag.registration, wag.claims.subject, wag.claims.nickname, now)
        .mapError(limit => WagError.AgentLimitReached(limit.registration))
    }

  /** Only keys of the matched registration's issuer are used (section 6.1). If no key matches, the WIP may have rotated
    * keys: refresh once and try again.
    */
  private def checkSignature(wag: UnverifiedWag): IO[WagError, Unit] =
    keys.keysFor(wag.registration).map(checks.checkSignature(wag, _)).flatMap {
      case SignatureCheck.Valid         => ZIO.unit
      case SignatureCheck.Invalid       => ZIO.fail(WagError.BadSignature)
      case SignatureCheck.NoMatchingKey =>
        keys.refresh(wag.registration).map(checks.checkSignature(wag, _)).flatMap {
          case SignatureCheck.Valid         => ZIO.unit
          case SignatureCheck.Invalid       => ZIO.fail(WagError.BadSignature)
          case SignatureCheck.NoMatchingKey => ZIO.fail(WagError.NoMatchingKey)
        }
    }
}

object WagValidator {
  val layer: URLayer[
    AuthorizationServerConfig & WipRegistrations & WipKeyResolver & ReplayGuard & AgentDirectory,
    WagValidator
  ] = ZLayer.derive[WagValidator]
}
