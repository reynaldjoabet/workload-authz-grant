package wag.server.validation

import cats.data.EitherT
import cats.effect.{Clock, Sync}
import cats.syntax.all.*

import wag.model.*
import wag.server.AuthorizationServerConfig
import wag.server.agent.{AgentDirectory, AgentKey, AgentRecord}
import wag.server.registration.{WipKeyResolver, WipRegistrations}

/** Checks a WAG the way an AS must (section 5.1 and section 6.1). */
final class WagValidator[F[_]: Sync](
    config: AuthorizationServerConfig,
    registrations: WipRegistrations,
    keys: WipKeyResolver[F],
    replay: ReplayGuard[F],
    agents: AgentDirectory[F]
) {

  private type Result[A] = EitherT[F, WagError, A]

  private val checks = WagChecks(config, registrations)

  /** [[authenticate]], then [[admit]]: every check of section 5.1 and section 6.1. */
  def validate(assertion: Assertion): F[Either[WagError, ValidatedWag]] =
    EitherT(authenticate(assertion)).flatMap(wag => EitherT(admit(wag)).as(wag)).value

  /** Everything but the Agent directory: the signature, the claims and single use of the `jti`.
    *
    * The time is read after the keys are found, which may take a fetch: a WAG that expires meanwhile is refused.
    */
  def authenticate(assertion: Assertion): F[Either[WagError, ValidatedWag]] = {
    val validated: Result[ValidatedWag] = for {
      unverified <- EitherT.fromEither[F](checks.beforeSignature(assertion))
      reg = unverified.registration
      _      <- verifySignature(unverified)
      now    <- EitherT.liftF(Clock[F].realTimeInstant)
      claims <- EitherT.fromEither[F](checks.checkClaims(unverified, now))
      _      <- EitherT(replay.firstUse(reg.id, claims.jwtId, checks.acceptedUntil(claims), now).map { fresh =>
        Either.cond(fresh, (), WagError.Replayed)
      })
    } yield ValidatedWag(reg, AgentKey(reg.id, claims.subject), claims)
    validated.value
  }

  /** Records the Agent, or refuses it if its registration accepts no more new Agents (section 10).
    *
    * The token endpoint calls this only once policy has granted the Agent something, so that Agents with no permission
    * here do not use up the registration's `maxAgents`.
    */
  def admit(wag: ValidatedWag): F[Either[WagError, AgentRecord]] =
    Clock[F].realTimeInstant.flatMap { now =>
      EitherT(agents.accept(wag.registration, wag.claims.subject, wag.claims.nickname, now))
        .leftMap(limit => WagError.AgentLimitReached(limit.registration): WagError)
        .value
    }

  /** Only keys of the matched registration's issuer are used (section 6.1). If no key matches, the WIP may have rotated
    * keys: refresh once and try again.
    */
  private def verifySignature(wag: UnverifiedWag): Result[Unit] =
    EitherT(keys.keysFor(wag.registration)).leftMap(WagError.KeysUnavailable(_)).flatMap { known =>
      checks.checkSignature(wag, known) match {
        case SignatureCheck.Valid         => EitherT.rightT(())
        case SignatureCheck.Invalid       => EitherT.leftT(WagError.BadSignature)
        case SignatureCheck.NoMatchingKey =>
          EitherT(keys.refresh(wag.registration)).leftMap(WagError.KeysUnavailable(_)).flatMap { fresh =>
            checks.checkSignature(wag, fresh) match {
              case SignatureCheck.Valid         => EitherT.rightT(())
              case SignatureCheck.Invalid       => EitherT.leftT(WagError.BadSignature)
              case SignatureCheck.NoMatchingKey => EitherT.leftT(WagError.NoMatchingKey)
            }
          }
      }
    }
}
