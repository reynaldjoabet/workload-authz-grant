package wag.zio.server.validation

import zio.{Clock, IO, URLayer, ZIO, ZLayer}

import wag.model.Assertion
import wag.server.AuthorizationServerConfig
import wag.server.registration.WipRegistrations
import wag.server.validation.{SignatureCheck, UnverifiedWag, ValidatedWag, WagChecks, WagError}
import wag.zio.server.agent.AgentDirectory
import wag.zio.server.registration.WipKeyResolver

/** Checks a WAG the way an AS must (section 5.1 and section 6.1). */
final class WagValidator(
    config: AuthorizationServerConfig,
    registrations: WipRegistrations,
    keys: WipKeyResolver,
    replay: ReplayGuard,
    agents: AgentDirectory
) {

  private val checks = WagChecks(config, registrations)

  def validate(assertion: Assertion): IO[WagError, ValidatedWag] =
    for {
      now        <- Clock.instant
      unverified <- ZIO.fromEither(checks.beforeSignature(assertion))
      reg = unverified.registration
      _      <- verifySignature(unverified)
      claims <- ZIO.fromEither(checks.checkClaims(unverified, now))
      _      <- ZIO
        .fail(WagError.Replayed)
        .unlessZIO(replay.firstUse(reg.id, claims.jwtId, checks.acceptedUntil(claims), now))
      record <- agents
        .accept(reg, claims.subject, claims.nickname, now)
        .mapError(limit => WagError.AgentLimitReached(limit.registration))
    } yield ValidatedWag(reg, record.key, claims)

  /** Only keys of the matched registration's issuer are used (section 6.1). If no key matches, the WIP may have rotated
    * keys: refresh once and try again.
    */
  private def verifySignature(wag: UnverifiedWag): IO[WagError, Unit] =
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
