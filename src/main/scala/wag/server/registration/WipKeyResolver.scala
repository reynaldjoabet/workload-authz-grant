package wag.server.registration

import cats.Applicative
import cats.effect.std.Mutex
import cats.effect.{Async, Clock, Ref}
import cats.syntax.all.*
import com.nimbusds.jose.jwk.JWKSet
import io.github.iltotore.iron.*
import java.net.URI
import java.time.Instant
import org.http4s.client.Client
import org.http4s.headers.Accept
import org.http4s.{MediaType, Method, Request, Uri}
import org.typelevel.log4cats.{LoggerFactory, StructuredLogger}
import scala.concurrent.duration.*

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
      ttl: NonNegativeDuration = NonNegativeDuration(10, MINUTES),
      minRefreshInterval: NonNegativeDuration = NonNegativeDuration(30, SECONDS),
      maxBodyBytes: ByteLimit = ByteLimit(512 * 1024),
      fetchTimeout: PositiveDuration = PositiveDuration(5, SECONDS),
      maxStale: NonNegativeDuration = NonNegativeDuration(1, HOURS)
  ): F[WipKeyResolver[F]] =
    (Ref.of[F, Map[RegistrationId, CacheEntry]](Map.empty), Ref.of[F, Map[RegistrationId, Mutex[F]]](Map.empty)).mapN {
      (cache, locks) =>
        HttpWipKeyResolver[F](
          LoggerFactory[F].getLoggerFromName(LoggerName),
          client,
          cache,
          locks,
          ttl,
          minRefreshInterval,
          maxBodyBytes,
          fetchTimeout,
          maxStale
        )
    }

  private[wag] val LoggerName = "wag.server.registration.WipKeyResolver"

  /** What is known about one registration's keys: the last ones fetched, and the last failure if it came after them. */
  private[wag] final case class CacheEntry(
      keys: Option[VerificationKeys],
      fetchedAt: Instant,
      failure: Option[String],
      failedAt: Instant
  )

  /** RFC 8414 section 3: the well-known segment goes between the host and the issuer's path. */
  private[wag] def rfc8414MetadataUrl(issuer: IssuerId): HttpsUrl = {
    val uri  = URI(issuer)
    val path = Option(uri.getRawPath).filterNot(p => p.isEmpty || p == "/").getOrElse("")
    // An IssuerId is an https URL without query or fragment, so adding to its path keeps it an HttpsUrl.
    HttpsUrl.assume(s"https://${uri.getRawAuthority}/.well-known/oauth-authorization-server$path")
  }

  /** OpenID Connect Discovery: the well-known segment is appended to the issuer. */
  private[wag] def oidcMetadataUrl(issuer: IssuerId): HttpsUrl =
    HttpsUrl.assume(issuer.stripSuffix("/") + "/.well-known/openid-configuration")
}

private final class HttpWipKeyResolver[F[_]: Async](
    logger: StructuredLogger[F],
    client: Client[F],
    cache: Ref[F, Map[RegistrationId, WipKeyResolver.CacheEntry]],
    locks: Ref[F, Map[RegistrationId, Mutex[F]]],
    ttl: FiniteDuration,
    minRefreshInterval: FiniteDuration,
    maxBodyBytes: ByteLimit,
    fetchTimeout: FiniteDuration,
    maxStale: FiniteDuration
) extends WipKeyResolver[F] {
  import WipKeyResolver.*

  def keysFor(reg: WipRegistration): F[Either[String, VerificationKeys]] =
    reg.keySource match {
      case KeySource.Jwks(set) => set.asRight[String].pure[F]
      case _                   => keysNoOlderThan(reg, ttl)
    }

  def refresh(reg: WipRegistration): F[Either[String, VerificationKeys]] =
    reg.keySource match {
      case KeySource.Jwks(set) => set.asRight[String].pure[F]
      case _                   => keysNoOlderThan(reg, minRefreshInterval)
    }

  /** Keys at most `maxAge` old, fetching them if needed. The cache is checked again under the lock, because another
    * request may have fetched while this one waited.
    */
  private def keysNoOlderThan(reg: WipRegistration, maxAge: FiniteDuration): F[Either[String, VerificationKeys]] =
    answerWithoutFetching(reg, maxAge).flatMap {
      case Some(result) => result.pure[F]
      case None         =>
        lockFor(reg.id).flatMap {
          _.lock.surround {
            answerWithoutFetching(reg, maxAge).flatMap {
              case Some(result) => result.pure[F]
              case None         => Clock[F].realTimeInstant.flatMap(now => fetch(reg).flatMap(recordFetch(reg, now, _)))
            }
          }
        }
    }

  /** The answer without fetching, if there is one: keys young enough, or a failure too recent to fetch again. */
  private def answerWithoutFetching(
      reg: WipRegistration,
      maxAge: FiniteDuration
  ): F[Option[Either[String, VerificationKeys]]] =
    (Clock[F].realTimeInstant, cache.get.map(_.get(reg.id))).mapN { (now, entry) =>
      entry.flatMap { c =>
        val young = c.keys.filter(_ => c.fetchedAt.plusMillis(maxAge.toMillis).isAfter(now))
        young.map(_.asRight[String]).orElse {
          c.failure
            .filter(_ => c.failedAt.plusMillis(minRefreshInterval.toMillis).isAfter(now))
            .map(staleKeysOr(c, _, now))
        }
      }
    }

  private def recordFetch(
      reg: WipRegistration,
      now: Instant,
      result: Either[String, VerificationKeys]
  ): F[Either[String, VerificationKeys]] =
    cache
      .modify { all =>
        val before = all.get(reg.id)
        result match {
          case Right(keys) =>
            val log =
              if (before.exists(_.failure.isDefined)) logger.info(context(reg))(recoveredMessage(reg))
              else Async[F].unit
            (all.updated(reg.id, CacheEntry(Some(keys), now, None, now)), (result, log))
          case Left(e) =>
            val entry  = before.fold(CacheEntry(None, now, Some(e), now))(_.copy(failure = Some(e), failedAt = now))
            val answer = staleKeysOr(entry, e, now)
            val log    = answer match {
              case Right(_) => logger.warn(context(reg))(staleKeysMessage(reg, e, entry.fetchedAt))
              case Left(_)  => logger.error(context(reg))(noKeysMessage(reg, e))
            }
            (all.updated(reg.id, entry), (answer, log))
        }
      }
      .flatMap { case (answer, log) => log.as(answer) }

  private def context(reg: WipRegistration): Map[String, String] =
    Map("registration" -> reg.id, "issuer" -> reg.issuer)

  private def noKeysMessage(reg: WipRegistration, e: String) =
    s"Fetching the keys of WIP registration ${reg.id} failed, and no earlier keys are usable: its token requests fail " +
      s"with temporarily_unavailable until a fetch works. $e"

  private def staleKeysMessage(reg: WipRegistration, e: String, fetchedAt: Instant) =
    s"Fetching the keys of WIP registration ${reg.id} failed; still using the keys fetched at $fetchedAt. $e"

  private def recoveredMessage(reg: WipRegistration) =
    s"Fetched the keys of WIP registration ${reg.id} again after a failure"

  /** The last keys fetched if they are less than `maxStale` old, otherwise the error. */
  private def staleKeysOr(c: CacheEntry, error: String, now: Instant): Either[String, VerificationKeys] =
    c.keys.filter(_ => c.fetchedAt.plusMillis(maxStale.toMillis).isAfter(now)).toRight(error)

  private def lockFor(id: RegistrationId): F[Mutex[F]] =
    Mutex[F].flatMap(fresh => locks.modify(all => all.get(id).fold((all.updated(id, fresh), fresh))(m => (all, m))))

  private def fetch(reg: WipRegistration): F[Either[String, VerificationKeys]] =
    reg.keySource match {
      case KeySource.Jwks(set)      => set.asRight[String].pure[F]
      case KeySource.JwksUrl(uri)   => fetchJwks(reg, uri)
      case KeySource.IssuerMetadata =>
        getString(rfc8414MetadataUrl(reg.issuer))
          .flatMap {
            case Right(body) => body.asRight[String].pure[F]
            case Left(_)     => getString(oidcMetadataUrl(reg.issuer))
          }
          .flatMap {
            case Left(e)     => e.asLeft[VerificationKeys].pure[F]
            case Right(body) =>
              jwksUriFromMetadata(reg.issuer, body) match {
                case Left(e)    => e.asLeft[VerificationKeys].pure[F]
                case Right(uri) => fetchJwks(reg, uri)
              }
          }
    }

  /** The metadata `issuer` MUST be identical to the registered issuer id (RFC 8414 section 3.3). */
  private def jwksUriFromMetadata(issuer: IssuerId, body: String): Either[String, HttpsUrl] =
    for {
      metadata <- IssuerMetadata.parse(body).leftMap(e => s"issuer metadata does not parse: $e")
      _        <- Either.cond(
        metadata.issuer == issuer,
        (),
        s"metadata issuer ${metadata.issuer} differs from registered $issuer"
      )
      uri <- HttpsUrl.either(metadata.jwksUri).leftMap(e => s"jwks_uri ${metadata.jwksUri}: $e")
    } yield uri

  private def fetchJwks(reg: WipRegistration, uri: HttpsUrl): F[Either[String, VerificationKeys]] =
    getString(uri).flatMap {
      case Left(e)     => e.asLeft[VerificationKeys].pure[F]
      case Right(body) =>
        Either.catchNonFatal(JWKSet.parse(body)) match {
          case Left(e)    => s"JWK Set at $uri does not parse: ${e.getMessage}".asLeft[VerificationKeys].pure[F]
          case Right(set) =>
            VerificationKeys.dropWeak(set) match {
              case Left(e)     => s"JWK Set at $uri: $e".asLeft[VerificationKeys].pure[F]
              case Right(keys) =>
                val dropped = set.getKeys.size - keys.getKeys.size
                val warn    =
                  if (dropped == 0) Async[F].unit
                  else
                    logger.warn(context(reg))(
                      s"Ignored $dropped RSA key(s) under ${VerificationKeys.MinRsaBits} bits in the JWK Set of WIP " +
                        s"registration ${reg.id} at $uri"
                    )
                warn.as(keys.asRight[String])
            }
        }
    }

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
                  resp.body.take(maxBodyBytes + 1L).compile.to(Array).map { bytes =>
                    if (bytes.length > maxBodyBytes) s"GET $url: response too large".asLeft[String]
                    else String(bytes, "UTF-8").asRight[String]
                  }
              },
            fetchTimeout,
            s"GET $url timed out after $fetchTimeout".asLeft[String].pure[F]
          )
          .handleError(e => s"GET $url failed: ${e.getMessage}".asLeft[String])
    }
}
