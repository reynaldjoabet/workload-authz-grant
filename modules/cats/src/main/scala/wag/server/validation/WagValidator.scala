package wag.server.validation

import cats.data.EitherT
import cats.effect.{Clock, Sync}
import cats.syntax.all.*

import wag.model.*
import wag.server.AuthorizationServerConfig
import wag.server.agent.AgentDirectory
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

  def validate(assertion: Assertion): F[Either[WagError, ValidatedWag]] = {
    val validated: Result[ValidatedWag] = for {
      now        <- EitherT.liftF(Clock[F].realTimeInstant)
      unverified <- EitherT.fromEither[F](checks.beforeSignature(assertion))
      reg = unverified.registration
      _      <- verifySignature(unverified)
      claims <- EitherT.fromEither[F](checks.checkClaims(unverified, now))
      _      <- EitherT(replay.firstUse(reg.id, claims.jwtId, checks.acceptedUntil(claims), now).map { fresh =>
        Either.cond(fresh, (), WagError.Replayed)
      })
      record <- EitherT(agents.accept(reg, claims.subject, claims.nickname, now))
        .leftMap(limit => WagError.AgentLimitReached(limit.registration))
    } yield ValidatedWag(reg, record.key, claims)
    validated.value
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
