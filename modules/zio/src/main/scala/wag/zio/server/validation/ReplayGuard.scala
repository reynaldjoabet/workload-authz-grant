package wag.zio.server.validation

import java.time.Instant
import zio.{Ref, UIO, ULayer, ZIO, ZLayer}

import wag.model.{JwtId, RegistrationId}
import wag.server.validation.UsedJwtIds

/** Single use of a WAG by `jti`.
  *
  * Optional in the draft (as in RFC 7523 section 3); whether reuse MUST be rejected is an open issue (section 9). `jti`
  * is only meaningful within its registration (section 6.1).
  */
trait ReplayGuard {

  /** True the first time this (registration, jti) is seen before `acceptedUntil`.
    *
    * It has no error type, because there is no safe answer when a shared store cannot be reached: turn that into a
    * defect (`orDie`), so the request fails and no token is issued.
    *
    * @param acceptedUntil
    *   when the AS stops accepting the assertion: its `exp` plus the allowed clock skew. The jti MUST be remembered
    *   until then, not just until `exp`, or the assertion could be used again in between.
    */
  def firstUse(registration: RegistrationId, jti: JwtId, acceptedUntil: Instant, now: Instant): UIO[Boolean]
}

object ReplayGuard {

  /** Lets a WAG be used any number of times until it expires. */
  val disabled: ULayer[ReplayGuard] =
    ZLayer.succeed[ReplayGuard]((_: RegistrationId, _: JwtId, _: Instant, _: Instant) => ZIO.succeed(true))

  /** In-process store, so one per AS: behind a load balancer, several instances need a shared one instead (e.g. Redis
    * `SET key value NX PX`), or a WAG could be used once on each.
    */
  val inMemory: ULayer[ReplayGuard] = ZLayer {
    Ref.make(UsedJwtIds.empty).map[ReplayGuard] {
      ref => (registration: RegistrationId, jti: JwtId, acceptedUntil: Instant, now: Instant) =>
        ref.modify(_.use(registration, jti, acceptedUntil, now).swap)
    }
  }
}
