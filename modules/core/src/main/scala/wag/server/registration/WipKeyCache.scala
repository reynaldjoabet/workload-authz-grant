package wag.server.registration

import java.time.Instant
import scala.concurrent.duration.FiniteDuration

import wag.model.*

/** What is known about one registration's keys: the last ones fetched, and the last failure if it came after them. */
private[wag] final case class CacheEntry(
    keys: Option[VerificationKeys],
    fetchedAt: Instant,
    failure: Option[String],
    failedAt: Instant
)

/** What recording a fetch leads to.
  *
  * @param answer
  *   for the request that caused the fetch: the keys to use, or why there are none
  */
private[wag] final case class RecordedFetch(
    cache: WipKeyCache,
    answer: Either[String, VerificationKeys],
    log: Option[KeyFetchLog]
)

/** The keys fetched so far, for the HTTP `WipKeyResolver` of each effect library. */
private[wag] final case class WipKeyCache(entries: Map[RegistrationId, CacheEntry], settings: WipKeyFetchSettings) {

  /** The answer without fetching, if there is one: keys at most `maxAge` old, or a failure too recent to fetch again.
    */
  def answerWithoutFetching(
      id: RegistrationId,
      maxAge: FiniteDuration,
      now: Instant
  ): Option[Either[String, VerificationKeys]] =
    entries.get(id).flatMap { c =>
      val young = c.keys.filter(_ => isWithin(maxAge, c.fetchedAt, now))
      young.map(Right(_)).orElse {
        c.failure
          .filter(_ => isWithin(settings.minRefreshInterval, c.failedAt, now))
          .map(staleKeysOr(c, _, now))
      }
    }

  def recordFetch(reg: WipRegistration, result: Either[String, VerificationKeys], now: Instant): RecordedFetch = {
    val before = entries.get(reg.id)
    result match {
      case Right(keys) =>
        val log = Option.when(before.exists(_.failure.isDefined))(KeyFetchLog.recovered(reg))
        RecordedFetch(updated(reg, CacheEntry(Some(keys), now, None, now)), result, log)
      case Left(e) =>
        val entry  = before.fold(CacheEntry(None, now, Some(e), now))(_.copy(failure = Some(e), failedAt = now))
        val answer = staleKeysOr(entry, e, now)
        val log    = answer match {
          case Right(_) => KeyFetchLog.usingStaleKeys(reg, e, entry.fetchedAt)
          case Left(_)  => KeyFetchLog.noKeysLeft(reg, e)
        }
        RecordedFetch(updated(reg, entry), answer, Some(log))
    }
  }

  private def updated(reg: WipRegistration, entry: CacheEntry): WipKeyCache =
    copy(entries = entries.updated(reg.id, entry))

  /** The last keys fetched if they are less than `maxStale` old, otherwise the error. */
  private def staleKeysOr(c: CacheEntry, error: String, now: Instant): Either[String, VerificationKeys] =
    c.keys.filter(_ => isWithin(settings.maxStale, c.fetchedAt, now)).toRight(error)

  private def isWithin(period: FiniteDuration, start: Instant, now: Instant): Boolean =
    start.plusMillis(period.toMillis).isAfter(now)
}

private[wag] object WipKeyCache {
  def empty(settings: WipKeyFetchSettings): WipKeyCache = WipKeyCache(Map.empty, settings)
}
