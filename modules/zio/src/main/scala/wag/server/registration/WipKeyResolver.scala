package wag.server.registration

import scala.concurrent.duration.FiniteDuration
import zio.http.Client
import zio.{Clock, IO, LogAnnotation, Ref, Scope, Semaphore, UIO, ULayer, URLayer, ZIO, ZLayer}

import wag.model.*
import wag.server.http.CommonHttpClient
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
    * `ZLayer.succeed(WipKeyFetchConfig.Default)` unless other times or limits are needed.
    *
    * '''Do not provide `Client.default`:''' with no `ssl` in its config, zio-http accepts any TLS certificate, so
    * anyone on the network path could answer with keys of their own and sign WAGs this AS accepts. Provide a
    * `Client.live` whose config has `.ssl(ClientSSLConfig.FromSystemTrustStore)`, as in the README.
    *
    * Only one fetch per registration runs at a time: requests that find the keys out of date wait for it and share its
    * result. After a failed fetch, nothing is fetched for that registration for `minRefreshInterval`, so a WIP that is
    * down is not hit by every token request.
    *
    * Logs with the registration and issuer as annotations: a failed fetch (ERROR if no keys are left to use, WARN if
    * recent ones still are), weak keys dropped from a fetched set (WARN), and the first fetch that works again (INFO).
    * It logs once per fetch, so no more often than `minRefreshInterval`.
    *
    * Fetches still running when the layer is released are stopped, before the client they use is closed.
    */
  val http: URLayer[Client & WipKeyFetchConfig, WipKeyResolver] = ZLayer.scoped {
    for {
      scope  <- ZIO.scope
      client <- ZIO.service[Client]
      config <- ZIO.service[WipKeyFetchConfig]
      cache  <- Ref.make(WipKeyCache.empty(config))
      locks  <- Ref.make(Map.empty[RegistrationId, Semaphore])
    } yield HttpWipKeyResolver(CommonHttpClient(client), cache, locks, config, scope)
  }
}

private final class HttpWipKeyResolver(
    http: CommonHttpClient,
    cache: Ref[WipKeyCache],
    locks: Ref[Map[RegistrationId, Semaphore]],
    config: WipKeyFetchConfig,
    scope: Scope
) extends WipKeyResolver {

  def keysFor(reg: WipRegistration): IO[WagError.KeysUnavailable, VerificationKeys] =
    keysNoOlderThan(reg, config.ttl)

  def refresh(reg: WipRegistration): IO[WagError.KeysUnavailable, VerificationKeys] =
    keysNoOlderThan(reg, config.minRefreshInterval)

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
      // The worker holds the permit until it records the result, even if the caller stops waiting.
      cachedOr(
        lockFor(reg.id).flatMap(_.withPermit(cachedOr(fetchAndRecord(reg, fetch))).forkIn(scope).flatMap(_.join))
      )

    val keys = reg.keySource match {
      case KeySource.Jwks(set)      => ZIO.succeed(set)
      case KeySource.JwksUrl(url)   => fetchedWith(fetchJwks(reg, url))
      case KeySource.IssuerMetadata => fetchedWith(fetchThroughMetadata(reg))
    }
    keys.mapError(WagError.KeysUnavailable(_))
  }

  /** Fetches and records the result, on a fiber of its own: a request that gives up (e.g. its client disconnects) stops
    * waiting, but the fetch goes on and its result is recorded for the requests behind it. (Not `uninterruptible`,
    * which would also stop the HTTP timeouts from interrupting the request.) Each HTTP request of a fetch has its own
    * timeout, so the fiber ends; it also ends with the layer.
    *
    * The time recorded is when the fetch ended, so that the wait after a failure and the age of the keys are counted
    * from then, not from before a fetch that may have taken several timeouts.
    */
  private def fetchAndRecord(
      reg: WipRegistration,
      fetch: IO[String, VerificationKeys]
  ): IO[String, VerificationKeys] =
    for {
      result <- fetch.either
      now    <- Clock.instant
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
    locks.get.flatMap {
      _.get(id) match {
        case Some(existing) => ZIO.succeed(existing)
        case None           =>
          Semaphore
            .make(1)
            .flatMap(fresh => locks.modify(all => all.get(id).fold((fresh, all.updated(id, fresh)))(s => (s, all))))
      }
    }

  private def fetchThroughMetadata(reg: WipRegistration): IO[String, VerificationKeys] =
    for {
      body <- getJson(WipKeyDocuments.rfc8414MetadataUrl(reg.issuer))
        .orElse(getJson(WipKeyDocuments.oidcMetadataUrl(reg.issuer)))
      url  <- ZIO.fromEither(WipKeyDocuments.jwksUriFromMetadata(reg.issuer, body))
      keys <- fetchJwks(reg, url)
    } yield keys

  private def fetchJwks(reg: WipRegistration, url: HttpsUrl): IO[String, VerificationKeys] =
    for {
      body   <- getJson(url)
      parsed <- ZIO.fromEither(WipKeyDocuments.parseJwks(url, body))
      _      <- write(KeyFetchLog.weakKeysIgnored(reg, url, parsed.weak)).when(parsed.weak > 0)
    } yield parsed.keys

  private def getJson(url: HttpsUrl): IO[String, String] =
    http.getJson(url, config.maxBodyBytes, config.fetchTimeout)
}
