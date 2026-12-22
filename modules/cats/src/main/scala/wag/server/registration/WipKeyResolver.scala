package wag.server.registration

import cats.Applicative
import cats.data.EitherT
import cats.effect.std.Mutex
import cats.effect.{Async, Clock, Ref}
import cats.syntax.all.*
import org.http4s.client.Client
import org.http4s.headers.Accept
import org.http4s.{MediaType, Method, Request, Uri}
import org.typelevel.log4cats.{LoggerFactory, StructuredLogger}
import scala.concurrent.duration.FiniteDuration

import wag.model.*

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
      ttl: NonNegativeDuration = WipKeyFetchSettings.Default.ttl,
      minRefreshInterval: NonNegativeDuration = WipKeyFetchSettings.Default.minRefreshInterval,
      maxBodyBytes: ByteLimit = WipKeyFetchSettings.Default.maxBodyBytes,
      fetchTimeout: PositiveDuration = WipKeyFetchSettings.Default.fetchTimeout,
      maxStale: NonNegativeDuration = WipKeyFetchSettings.Default.maxStale
  ): F[WipKeyResolver[F]] = {
    val settings = WipKeyFetchSettings(ttl, minRefreshInterval, maxBodyBytes, fetchTimeout, maxStale)
    (Ref.of[F, WipKeyCache](WipKeyCache.empty(settings)), Ref.of[F, Map[RegistrationId, Mutex[F]]](Map.empty)).mapN {
      (cache, locks) =>
        HttpWipKeyResolver[F](LoggerFactory[F].getLoggerFromName(LoggerName), client, cache, locks, settings)
    }
  }

  private[wag] val LoggerName = "wag.server.registration.WipKeyResolver"
}

private final class HttpWipKeyResolver[F[_]: Async](
    logger: StructuredLogger[F],
    client: Client[F],
    cache: Ref[F, WipKeyCache],
    locks: Ref[F, Map[RegistrationId, Mutex[F]]],
    settings: WipKeyFetchSettings
) extends WipKeyResolver[F] {

  def keysFor(reg: WipRegistration): F[Either[String, VerificationKeys]] = keysNoOlderThan(reg, settings.ttl)

  def refresh(reg: WipRegistration): F[Either[String, VerificationKeys]] =
    keysNoOlderThan(reg, settings.minRefreshInterval)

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

  private def fetchAndRecord(
      reg: WipRegistration,
      fetch: F[Either[String, VerificationKeys]]
  ): F[Either[String, VerificationKeys]] =
    for {
      now    <- Clock[F].realTimeInstant
      result <- fetch
      done   <- cache.modify { known =>
        val recorded = known.recordFetch(reg, result, now)
        (recorded.cache, recorded)
      }
      _ <- done.log.traverse_(write)
    } yield done.answer

  private def write(line: KeyFetchLog): F[Unit] = line.level match {
    case KeyFetchLog.Level.Info  => logger.info(line.context)(line.message)
    case KeyFetchLog.Level.Warn  => logger.warn(line.context)(line.message)
    case KeyFetchLog.Level.Error => logger.error(line.context)(line.message)
  }

  private def lockFor(id: RegistrationId): F[Mutex[F]] =
    Mutex[F].flatMap(fresh => locks.modify(all => all.get(id).fold((all.updated(id, fresh), fresh))(m => (all, m))))

  private def fetchThroughMetadata(reg: WipRegistration): F[Either[String, VerificationKeys]] =
    (for {
      body <- EitherT(getString(WipKeyDocuments.rfc8414MetadataUrl(reg.issuer)))
        .orElse(EitherT(getString(WipKeyDocuments.oidcMetadataUrl(reg.issuer))))
      url  <- EitherT.fromEither[F](WipKeyDocuments.jwksUriFromMetadata(reg.issuer, body))
      keys <- EitherT(fetchJwks(reg, url))
    } yield keys).value

  private def fetchJwks(reg: WipRegistration, url: HttpsUrl): F[Either[String, VerificationKeys]] =
    (for {
      body   <- EitherT(getString(url))
      parsed <- EitherT.fromEither[F](WipKeyDocuments.parseJwks(url, body))
      _      <- EitherT.liftF(write(KeyFetchLog.weakKeysIgnored(reg, url, parsed.weak)).whenA(parsed.weak > 0))
    } yield parsed.keys).value

  private def getString(url: HttpsUrl): F[Either[String, String]] =
    Uri.fromString(url) match {
      case Left(e)    => s"bad URL $url: ${e.message}".asLeft[String].pure[F]
      case Right(uri) =>
        val req = Request[F](Method.GET, uri).putHeaders(Accept(MediaType.application.json))
        Async[F]
          .timeoutTo(
            client
              .run(req)
              .use { resp =>
                if (resp.status.code != 200) s"GET $url returned ${resp.status.code}".asLeft[String].pure[F]
                else
                  resp.body.take(settings.maxBodyBytes + 1L).compile.to(Array).map { bytes =>
                    if (bytes.length > settings.maxBodyBytes) s"GET $url: response too large".asLeft[String]
                    else String(bytes, "UTF-8").asRight[String]
                  }
              },
            settings.fetchTimeout,
            s"GET $url timed out after ${settings.fetchTimeout}".asLeft[String].pure[F]
          )
          .handleError(e => s"GET $url failed: ${e.getMessage}".asLeft[String])
    }
}
