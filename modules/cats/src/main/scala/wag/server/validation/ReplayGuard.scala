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

  /** True the first time this (registration, jti) is seen before `acceptedUntil`.
    *
    * @param acceptedUntil
    *   when the AS stops accepting the assertion: its `exp` plus the allowed clock skew. The jti MUST be remembered
    *   until then, not just until `exp`, or the assertion could be used again in between.
    */
  def firstUse(registration: RegistrationId, jti: JwtId, acceptedUntil: Instant, now: Instant): F[Boolean]
}

object ReplayGuard {

  def disabled[F[_]: Applicative]: ReplayGuard[F] =
    (_: RegistrationId, _: JwtId, _: Instant, _: Instant) => true.pure[F]

  /** In-process store, so one per AS: behind a load balancer, several instances need a shared one instead (e.g. Redis
    * `SET key value NX PX`), or a WAG could be used once on each.
    *
    * Entries are dropped once the assertion would be refused as expired anyway, in one sweep at most once a second
    * rather than on every request.
    */
  def inMemory[F[_]: Sync]: F[ReplayGuard[F]] =
    Ref.of[F, UsedJwtIds](UsedJwtIds.empty).map {
      ref => (registration: RegistrationId, jti: JwtId, acceptedUntil: Instant, now: Instant) =>
        ref.modify(_.use(registration, jti, acceptedUntil, now))
    }
}
