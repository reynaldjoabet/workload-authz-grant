package wag.server.validation

import java.time.Instant

import wag.model.{JwtId, RegistrationId}

/** The `jti`s seen so far, for the in-memory `ReplayGuard` of each effect library.
  *
  * Entries are dropped once the assertion would be refused as expired anyway, in one sweep at most once a second rather
  * than on every request.
  */
private[wag] final case class UsedJwtIds(until: Map[(RegistrationId, JwtId), Instant], nextSweep: Instant) {

  /** Records a use, and says whether it is the first one. */
  def use(registration: RegistrationId, jti: JwtId, acceptedUntil: Instant, now: Instant): (UsedJwtIds, Boolean) = {
    // Sweep at most once a second, and also if the clock jumped back past the scheduled sweep.
    val sweep = !now.isBefore(nextSweep) || nextSweep.isAfter(now.plusSeconds(1))
    val live  = if (sweep) until.filter { case (_, end) => end.isAfter(now) } else until
    val next  = if (sweep) now.plusSeconds(1) else nextSweep
    val key   = (registration, jti)
    // An entry the sweep has not reached yet may have expired: it does not count.
    if (live.get(key).exists(_.isAfter(now))) (UsedJwtIds(live, next), false)
    else (UsedJwtIds(live.updated(key, acceptedUntil), next), true)
  }
}

private[wag] object UsedJwtIds {
  val empty: UsedJwtIds = UsedJwtIds(Map.empty, Instant.MIN)
}
