package wag.zio.server.registration

import java.nio.charset.StandardCharsets.UTF_8
import scala.concurrent.duration.FiniteDuration
import zio.http.{Client, Header, MediaType, Request, URL}
import zio.{Clock, Duration, IO, LogAnnotation, Ref, Semaphore, UIO, ULayer, URLayer, ZIO, ZLayer}

import wag.model.*
import wag.server.registration.{
  KeyFetchLog,
  KeySource,
  WipKeyCache,
  WipKeyDocuments,
  WipKeyFetchSettings,
  WipRegistration
}
import wag.server.validation.WagError

/** Finds the verification keys of a registered WIP (section 6.1).
  *
  * Keys only ever come from the registration. Nothing in an assertion (jku, jwk, x5u) is used to locate or supply a key
  * (RFC 8725 sections 3.8 and 3.10).
  */
trait WipKeyResolver {

  /** The registration's current keys, cached where they are fetched. */
  def keysFor(reg: WipRegistration): IO[WagError.KeysUnavailable, VerificationKeys]

  /** Fetch again, e.g. because no key matched the assertion's `kid` after a rotation. May return the cached set if it
    * was fetched very recently.
    */
  def refresh(reg: WipRegistration): IO[WagError.KeysUnavailable, VerificationKeys]
}

object WipKeyResolver {

  /** Supports only [[wag.server.registration.KeySource.Jwks]], for tests and setups with hand-entered keys. */
  val static: ULayer[WipKeyResolver] = ZLayer.succeed[WipKeyResolver] {
    new WipKeyResolver {
      def keysFor(reg: WipRegistration): IO[WagError.KeysUnavailable, VerificationKeys] = reg.keySource match {
        case KeySource.Jwks(set) => ZIO.succeed(set)
        case other => ZIO.fail(WagError.KeysUnavailable(s"${reg.id}: key source $other needs an HTTP resolver"))
      }
      def refresh(reg: WipRegistration): IO[WagError.KeysUnavailable, VerificationKeys] = keysFor(reg)
    }
  }

  /** Fetches JWK Set URLs and issuer metadata over HTTPS, with a cache. Provide
    * `ZLayer.succeed(WipKeyFetchSettings.Default)` unless other times or limits are needed.
    *
    * Only one fetch per registration runs at a time: requests that find the keys out of date wait for it and share its
    * result. After a failed fetch, nothing is fetched for that registration for `minRefreshInterval`, so a WIP that is
    * down is not hit by every token request.
    *
    * Logs with the registration and issuer as annotations: a failed fetch (ERROR if no keys are left to use, WARN if
    * recent ones still are), weak keys dropped from a fetched set (WARN), and the first fetch that works again (INFO).
    * It logs once per fetch, so no more often than `minRefreshInterval`.
    */
  val http: URLayer[Client & WipKeyFetchSettings, WipKeyResolver] = ZLayer {
    for {
      client   <- ZIO.service[Client]
      settings <- ZIO.service[WipKeyFetchSettings]
      cache    <- Ref.make(WipKeyCache.empty(settings))
      locks    <- Ref.make(Map.empty[RegistrationId, Semaphore])
    } yield HttpWipKeyResolver(client, cache, locks, settings)
  }
}

private final class HttpWipKeyResolver(
    client: Client,
    cache: Ref[WipKeyCache],
    locks: Ref[Map[RegistrationId, Semaphore]],
    settings: WipKeyFetchSettings
) extends WipKeyResolver {

  def keysFor(reg: WipRegistration): IO[WagError.KeysUnavailable, VerificationKeys] =
    keysNoOlderThan(reg, settings.ttl)

  def refresh(reg: WipRegistration): IO[WagError.KeysUnavailable, VerificationKeys] =
    keysNoOlderThan(reg, settings.minRefreshInterval)

  /** Keys at most `maxAge` old, fetching them if needed. The cache is checked again under the lock, because another
    * request may have fetched while this one waited.
    */
  private def keysNoOlderThan(
      reg: WipRegistration,
      maxAge: FiniteDuration
  ): IO[WagError.KeysUnavailable, VerificationKeys] = {
    def cachedOr(otherwise: IO[String, VerificationKeys]): IO[String, VerificationKeys] =
      Clock.instant.zip(cache.get).flatMap { (now, known) =>
        known.answerWithoutFetching(reg.id, maxAge, now).fold(otherwise)(ZIO.fromEither(_))
      }

    def fetchedWith(fetch: IO[String, VerificationKeys]): IO[String, VerificationKeys] =
      cachedOr(lockFor(reg.id).flatMap(_.withPermit(cachedOr(fetchAndRecord(reg, fetch)))))

    val keys = reg.keySource match {
      case KeySource.Jwks(set)      => ZIO.succeed(set)
      case KeySource.JwksUrl(url)   => fetchedWith(fetchJwks(reg, url))
      case KeySource.IssuerMetadata => fetchedWith(fetchThroughMetadata(reg))
    }
    keys.mapError(WagError.KeysUnavailable(_))
  }

  private def fetchAndRecord(
      reg: WipRegistration,
      fetch: IO[String, VerificationKeys]
  ): IO[String, VerificationKeys] =
    for {
      now    <- Clock.instant
      result <- fetch.either
      done   <- cache.modify { known =>
        val recorded = known.recordFetch(reg, result, now)
        (recorded, recorded.cache)
      }
      _    <- ZIO.foreachDiscard(done.log)(write)
      keys <- ZIO.fromEither(done.answer)
    } yield keys

  private def write(line: KeyFetchLog): UIO[Unit] =
    ZIO.logAnnotate(line.context.map(LogAnnotation(_, _)).toSet) {
      line.level match {
        case KeyFetchLog.Level.Info  => ZIO.logInfo(line.message)
        case KeyFetchLog.Level.Warn  => ZIO.logWarning(line.message)
        case KeyFetchLog.Level.Error => ZIO.logError(line.message)
      }
    }

  private def lockFor(id: RegistrationId): UIO[Semaphore] =
    Semaphore
      .make(1)
      .flatMap(fresh => locks.modify(all => all.get(id).fold((fresh, all.updated(id, fresh)))(s => (s, all))))

  private def fetchThroughMetadata(reg: WipRegistration): IO[String, VerificationKeys] =
    for {
      body <- getString(WipKeyDocuments.rfc8414MetadataUrl(reg.issuer))
        .orElse(getString(WipKeyDocuments.oidcMetadataUrl(reg.issuer)))
      url  <- ZIO.fromEither(WipKeyDocuments.jwksUriFromMetadata(reg.issuer, body))
      keys <- fetchJwks(reg, url)
    } yield keys

  private def fetchJwks(reg: WipRegistration, url: HttpsUrl): IO[String, VerificationKeys] =
    for {
      body   <- getString(url)
      parsed <- ZIO.fromEither(WipKeyDocuments.parseJwks(url, body))
      _      <- write(KeyFetchLog.weakKeysIgnored(reg, url, parsed.weak)).when(parsed.weak > 0)
    } yield parsed.keys

  private def getString(url: HttpsUrl): IO[String, String] =
    ZIO.fromEither(URL.decode(url)).mapError(e => s"bad URL $url: ${e.getMessage}").flatMap { target =>
      val request = Request.get(target).addHeader(Header.Accept(MediaType.application.json))
      // The scope ends with the block, so a response that is refused is not read any further.
      ZIO
        .scoped {
          client(request).mapError(failed(url, _)).flatMap { response =>
            if (response.status.code != 200) ZIO.fail(s"GET $url returned ${response.status.code}")
            else
              response.body.asStream.take(settings.maxBodyBytes + 1L).runCollect.mapError(failed(url, _)).flatMap {
                bytes =>
                  if (bytes.length > settings.maxBodyBytes) ZIO.fail(s"GET $url: response too large")
                  else ZIO.succeed(String(bytes.toArray, UTF_8))
              }
          }
        }
        .timeoutFail(s"GET $url timed out after ${settings.fetchTimeout}")(Duration.fromScala(settings.fetchTimeout))
    }

  private def failed(url: HttpsUrl, e: Throwable): String = s"GET $url failed: ${e.getMessage}"
}
