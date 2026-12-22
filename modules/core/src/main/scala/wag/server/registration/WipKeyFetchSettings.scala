package wag.server.registration

import scala.concurrent.duration.*

import wag.model.*

/** How an AS fetches and caches the keys of its WIPs.
  *
  * @param ttl
  *   how long fetched keys are used before fetching again
  * @param minRefreshInterval
  *   the least time between two fetches for an unknown `kid`, so that those cannot make the AS hammer the WIP. It is
  *   also the wait after a failed fetch.
  * @param maxBodyBytes
  *   the largest metadata document or JWK Set read
  * @param fetchTimeout
  *   how long one HTTP request may take; fetching through issuer metadata makes two or three
  * @param maxStale
  *   when fetching fails, keys fetched less than this long ago are still used, so a WIP that is down for a while does
  *   not stop its Agents at once
  */
final case class WipKeyFetchSettings(
    ttl: NonNegativeDuration = NonNegativeDuration(10, MINUTES),
    minRefreshInterval: NonNegativeDuration = NonNegativeDuration(30, SECONDS),
    maxBodyBytes: ByteLimit = ByteLimit(512 * 1024),
    fetchTimeout: PositiveDuration = PositiveDuration(5, SECONDS),
    maxStale: NonNegativeDuration = NonNegativeDuration(1, HOURS)
)

object WipKeyFetchSettings {
  val Default: WipKeyFetchSettings = WipKeyFetchSettings()
}
