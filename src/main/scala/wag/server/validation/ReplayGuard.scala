package wag.server.validation

import cats.Applicative
import cats.effect.{Ref, Sync}
import cats.syntax.all.*
import java.time.Instant

import wag.model.{JwtId, RegistrationId}

/** Single use of a WAG by `jti`.
  *
  * Optional in the draft (as in RFC 7523 section 3); whether reuse MUST be rejected is an open issue (section 9). `jti`
  * is only meaningful within its registration (section 6.1).
  */
trait ReplayGuard[F[_]] {

  /** True the first time this (registration, jti) is seen before `expiresAt`. */
  def firstUse(registration: RegistrationId, jti: JwtId, expiresAt: Instant, now: Instant): F[Boolean]
}

object ReplayGuard {

  def disabled[F[_]: Applicative]: ReplayGuard[F] =
    (_: RegistrationId, _: JwtId, _: Instant, _: Instant) => true.pure[F]

  /** In-process store; entries are dropped once the assertion would have expired anyway. */
  def inMemory[F[_]: Sync]: F[ReplayGuard[F]] =
    Ref.of[F, Map[(RegistrationId, JwtId), Instant]](Map.empty).map {
      seen => (registration: RegistrationId, jti: JwtId, expiresAt: Instant, now: Instant) =>
        seen.modify { m =>
          val live = m.filter { case (_, exp) => exp.isAfter(now) }
          val key  = (registration, jti)
          if (live.contains(key)) (live, false) else (live.updated(key, expiresAt), true)
        }
    }
}
