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
  def http[F[_]: Async](
      client: Client[F],
      ttl: FiniteDuration = 10.minutes,
      minRefreshInterval: FiniteDuration = 30.seconds,
      maxBodyBytes: ByteLimit = ByteLimit(512 * 1024),
      fetchTimeout: FiniteDuration = 5.seconds,
      maxStale: FiniteDuration = 1.hour
  ): F[WipKeyResolver[F]] =
    (Ref.of[F, Map[RegistrationId, Cached]](Map.empty), Ref.of[F, Map[RegistrationId, Mutex[F]]](Map.empty)).mapN {
      (cache, locks) =>
        new HttpWipKeyResolver[F](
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

  /** What is known about one registration's keys: the last ones fetched, and the last failure if it came after them. */
  private[wag] final case class Cached(
      keys: Option[VerificationKeys],
      fetchedAt: Instant,
      failure: Option[String],
      failedAt: Instant
  )

  /** RFC 8414 section 3: the well-known segment goes between the host and the issuer's path. */
  private[wag] def rfc8414MetadataUrl(issuer: IssuerId): HttpsUrl = {
    val uri  = new URI(issuer)
    val path = Option(uri.getRawPath).filterNot(p => p.isEmpty || p == "/").getOrElse("")
    // An IssuerId is an https URL without query or fragment, so adding to its path keeps it an HttpsUrl.
    HttpsUrl.assume(s"https://${uri.getRawAuthority}/.well-known/oauth-authorization-server$path")
  }

  /** OpenID Connect Discovery: the well-known segment is appended to the issuer. */
  private[wag] def oidcMetadataUrl(issuer: IssuerId): HttpsUrl =
    HttpsUrl.assume(issuer.stripSuffix("/") + "/.well-known/openid-configuration")
}

private final class HttpWipKeyResolver[F[_]: Async](
    client: Client[F],
    cache: Ref[F, Map[RegistrationId, WipKeyResolver.Cached]],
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
      case _                   => cached(reg, ttl)
    }

  def refresh(reg: WipRegistration): F[Either[String, VerificationKeys]] =
    reg.keySource match {
      case KeySource.Jwks(set) => set.asRight[String].pure[F]
      case _                   => cached(reg, minRefreshInterval)
    }

  /** Keys at most `maxAge` old, fetching them if needed. The cache is checked again under the lock, because another
    * request may have fetched while this one waited.
    */
  private def cached(reg: WipRegistration, maxAge: FiniteDuration): F[Either[String, VerificationKeys]] =
    answer(reg, maxAge).flatMap {
      case Some(result) => result.pure[F]
      case None         =>
        lockFor(reg.id).flatMap {
          _.lock.surround {
            answer(reg, maxAge).flatMap {
              case Some(result) => result.pure[F]
              case None         => Clock[F].realTimeInstant.flatMap(now => fetch(reg).flatMap(record(reg, now, _)))
            }
          }
        }
    }

  /** The answer without fetching, if there is one: keys young enough, or a failure too recent to fetch again. */
  private def answer(reg: WipRegistration, maxAge: FiniteDuration): F[Option[Either[String, VerificationKeys]]] =
    (Clock[F].realTimeInstant, cache.get.map(_.get(reg.id))).mapN { (now, entry) =>
      entry.flatMap { c =>
        val young = c.keys.filter(_ => c.fetchedAt.plusMillis(maxAge.toMillis).isAfter(now))
        young.map(_.asRight[String]).orElse {
          c.failure.filter(_ => c.failedAt.plusMillis(minRefreshInterval.toMillis).isAfter(now)).map(staleOr(c, _, now))
        }
      }
    }

  private def record(
      reg: WipRegistration,
      now: Instant,
      result: Either[String, VerificationKeys]
  ): F[Either[String, VerificationKeys]] =
    cache.modify { all =>
      val before = all.get(reg.id)
      result match {
        case Right(keys) => (all.updated(reg.id, Cached(Some(keys), now, None, now)), result)
        case Left(e)     =>
          val entry = before.fold(Cached(None, now, Some(e), now))(_.copy(failure = Some(e), failedAt = now))
          (all.updated(reg.id, entry), staleOr(entry, e, now))
      }
    }

  /** The last keys fetched if they are less than `maxStale` old, otherwise the error. */
  private def staleOr(c: Cached, error: String, now: Instant): Either[String, VerificationKeys] =
    c.keys.filter(_ => c.fetchedAt.plusMillis(maxStale.toMillis).isAfter(now)).toRight(error)

  private def lockFor(id: RegistrationId): F[Mutex[F]] =
    Mutex[F].flatMap(fresh => locks.modify(all => all.get(id).fold((all.updated(id, fresh), fresh))(m => (all, m))))

  private def fetch(reg: WipRegistration): F[Either[String, VerificationKeys]] =
    reg.keySource match {
      case KeySource.Jwks(set)      => set.asRight[String].pure[F]
      case KeySource.JwksUrl(uri)   => fetchJwks(uri)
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
                case Right(uri) => fetchJwks(uri)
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

  private def fetchJwks(uri: HttpsUrl): F[Either[String, VerificationKeys]] =
    getString(uri).map(_.flatMap { body =>
      Either
        .catchNonFatal(JWKSet.parse(body))
        .leftMap(e => s"JWK Set at $uri does not parse: ${e.getMessage}")
        .flatMap(set => VerificationKeys.dropWeak(set).leftMap(e => s"JWK Set at $uri: $e"))
    })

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
                    else new String(bytes, "UTF-8").asRight[String]
                  }
              },
            fetchTimeout,
            s"GET $url timed out after $fetchTimeout".asLeft[String].pure[F]
          )
          .handleError(e => s"GET $url failed: ${e.getMessage}".asLeft[String])
    }
}
