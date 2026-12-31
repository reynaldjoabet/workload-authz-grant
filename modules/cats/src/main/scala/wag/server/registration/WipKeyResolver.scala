package wag.server.registration

import cats.Applicative
import cats.data.EitherT
import cats.effect.std.Mutex
import cats.effect.{Async, Clock, Ref}
import cats.syntax.all.*
import org.http4s.client.Client
import org.typelevel.log4cats.{LoggerFactory, StructuredLogger}
import scala.concurrent.duration.FiniteDuration

import wag.model.*
import wag.server.http.CommonHttpClient

/** Finds the verification keys of a registered WIP (section 6.1).
  *
  * Keys only ever come from the registration. Nothing in an assertion (jku, jwk, x5u) is used to locate or supply a key
  * (RFC 8725 sections 3.8 and 3.10).
  */
trait WipKeyResolver[F[_]] {

  /** The registration's current keys, cached where they are fetched. */
  def keysFor(reg: WipRegistration): F[Either[String, VerificationKeys]]

  /** Fetch again, e.g. because no key matched the assertion's `kid` after a rotation. May return the cached set if it
    * was fetched very recently.
    */
  def refresh(reg: WipRegistration): F[Either[String, VerificationKeys]]
}

object WipKeyResolver {

  /** Supports only [[KeySource.Jwks]], for tests and setups with hand-entered keys. */
  def static[F[_]: Applicative]: WipKeyResolver[F] = new WipKeyResolver[F] {
    def keysFor(reg: WipRegistration): F[Either[String, VerificationKeys]] = reg.keySource match {
      case KeySource.Jwks(set) => set.asRight[String].pure[F]
      case other => s"${reg.id}: key source $other needs an HTTP resolver".asLeft[VerificationKeys].pure[F]
    }
    def refresh(reg: WipRegistration): F[Either[String, VerificationKeys]] = keysFor(reg)
  }

  /** Fetches JWK Set URLs and issuer metadata over HTTPS, with a cache.
    *
    * Only one fetch per registration runs at a time: requests that find the keys out of date wait for it and share its
    * result. After a failed fetch, nothing is fetched for that registration for `minRefreshInterval`, so a WIP that is
    * down is not hit by every token request.
    *
    * Logs to `wag.server.registration.WipKeyResolver`, with the registration and issuer in the context: a failed fetch
    * (ERROR if no keys are left to use, WARN if recent ones still are), weak keys dropped from a fetched set (WARN),
    * and the first fetch that works again (INFO). It logs once per fetch, so no more often than `minRefreshInterval`.
    *
    * @param ttl
    *   how long fetched keys are used before fetching again
    * @param minRefreshInterval
    *   [[WipKeyResolver.refresh]] does not fetch more often than this, so unknown `kid`s cannot make the AS hammer the
    *   WIP. It is also the wait after a failed fetch.
    * @param fetchTimeout
    *   how long one HTTP request may take; fetching through issuer metadata makes two or three
    * @param maxStale
    *   when fetching fails, keys fetched less than this long ago are still used, so a WIP that is down for a while does
    *   not stop its Agents at once
    */
  def http[F[_]: {Async, LoggerFactory}](
      client: Client[F],
      ttl: PositiveDuration = WipKeyFetchConfig.Default.ttl,
      minRefreshInterval: PositiveDuration = WipKeyFetchConfig.Default.minRefreshInterval,
      maxBodyBytes: ByteLimit = WipKeyFetchConfig.Default.maxBodyBytes,
      fetchTimeout: PositiveDuration = WipKeyFetchConfig.Default.fetchTimeout,
      maxStale: PositiveDuration = WipKeyFetchConfig.Default.maxStale
  ): F[WipKeyResolver[F]] = {
    val config = WipKeyFetchConfig(ttl, minRefreshInterval, maxBodyBytes, fetchTimeout, maxStale)
    (Ref.of[F, WipKeyCache](WipKeyCache.empty(config)), Ref.of[F, Map[RegistrationId, Mutex[F]]](Map.empty)).mapN {
      (cache, locks) =>
        HttpWipKeyResolver[F](
          LoggerFactory[F].getLoggerFromName(LoggerName),
          CommonHttpClient[F](client),
          cache,
          locks,
          config
        )
    }
  }

  private[wag] val LoggerName = "wag.server.registration.WipKeyResolver"
}

private final class HttpWipKeyResolver[F[_]: Async](
    logger: StructuredLogger[F],
    http: CommonHttpClient[F],
    cache: Ref[F, WipKeyCache],
    locks: Ref[F, Map[RegistrationId, Mutex[F]]],
    config: WipKeyFetchConfig
) extends WipKeyResolver[F] {

  def keysFor(reg: WipRegistration): F[Either[String, VerificationKeys]] = keysNoOlderThan(reg, config.ttl)

  def refresh(reg: WipRegistration): F[Either[String, VerificationKeys]] =
    keysNoOlderThan(reg, config.minRefreshInterval)

  /** Keys at most `maxAge` old, fetching them if needed. The cache is checked again under the lock, because another
    * request may have fetched while this one waited.
    */
  private def keysNoOlderThan(reg: WipRegistration, maxAge: FiniteDuration): F[Either[String, VerificationKeys]] = {
    def cachedOr(otherwise: F[Either[String, VerificationKeys]]): F[Either[String, VerificationKeys]] =
      (Clock[F].realTimeInstant, cache.get)
        .mapN((now, known) => known.answerWithoutFetching(reg.id, maxAge, now))
        .flatMap(_.fold(otherwise)(_.pure[F]))

    def fetchedWith(fetch: F[Either[String, VerificationKeys]]): F[Either[String, VerificationKeys]] =
      cachedOr(lockFor(reg.id).flatMap(_.lock.surround(cachedOr(fetchAndRecord(reg, fetch)))))

    reg.keySource match {
      case KeySource.Jwks(set)      => set.asRight[String].pure[F]
      case KeySource.JwksUrl(url)   => fetchedWith(fetchJwks(reg, url))
      case KeySource.IssuerMetadata => fetchedWith(fetchThroughMetadata(reg))
    }
  }

  /** Fetches and records the result. Not cancelable, so that a request that gives up (e.g. its client disconnects) does
    * not throw away a fetch the requests waiting behind it need: they would each start it again. Each HTTP request of a
    * fetch has its own timeout, so this ends.
    *
    * The time recorded is when the fetch ended, so that the wait after a failure and the age of the keys are counted
    * from then, not from before a fetch that may have taken several timeouts.
    */
  private def fetchAndRecord(
      reg: WipRegistration,
      fetch: F[Either[String, VerificationKeys]]
  ): F[Either[String, VerificationKeys]] =
    Async[F].uncancelable { _ =>
      for {
        result <- fetch
        now    <- Clock[F].realTimeInstant
        done   <- cache.modify { known =>
          val recorded = known.recordFetch(reg, result, now)
          (recorded.cache, recorded)
        }
        _ <- done.log.traverse_(write)
      } yield done.answer
    }

  private def write(line: KeyFetchLog): F[Unit] = line.level match {
    case KeyFetchLog.Level.Info  => logger.info(line.context)(line.message)
    case KeyFetchLog.Level.Warn  => logger.warn(line.context)(line.message)
    case KeyFetchLog.Level.Error => logger.error(line.context)(line.message)
  }

  private def lockFor(id: RegistrationId): F[Mutex[F]] =
    locks.get.flatMap {
      _.get(id) match {
        case Some(existing) => existing.pure[F]
        case None           =>
          Mutex[F].flatMap(fresh =>
            locks.modify(all => all.get(id).fold((all.updated(id, fresh), fresh))(m => (all, m)))
          )
      }
    }

  private def fetchThroughMetadata(reg: WipRegistration): F[Either[String, VerificationKeys]] =
    (for {
      body <- EitherT(getJson(WipKeyDocuments.rfc8414MetadataUrl(reg.issuer)))
        .orElse(EitherT(getJson(WipKeyDocuments.oidcMetadataUrl(reg.issuer))))
      url  <- EitherT.fromEither[F](WipKeyDocuments.jwksUriFromMetadata(reg.issuer, body))
      keys <- EitherT(fetchJwks(reg, url))
    } yield keys).value

  private def fetchJwks(reg: WipRegistration, url: HttpsUrl): F[Either[String, VerificationKeys]] =
    (for {
      body   <- EitherT(getJson(url))
      parsed <- EitherT.fromEither[F](WipKeyDocuments.parseJwks(url, body))
      _      <- EitherT.liftF(write(KeyFetchLog.weakKeysIgnored(reg, url, parsed.weak)).whenA(parsed.weak > 0))
    } yield parsed.keys).value

  private def getJson(url: HttpsUrl): F[Either[String, String]] =
    http.getJson(url, config.maxBodyBytes, config.fetchTimeout)
}
