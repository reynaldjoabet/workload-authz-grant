package wag.server.registration

import cats.Applicative
import cats.effect.{Async, Clock, Ref}
import cats.syntax.all.*
import com.nimbusds.jose.jwk.JWKSet
import io.circe.parser.parse as parseJson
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
    * @param ttl
    *   how long fetched keys are used before fetching again
    * @param minRefreshInterval
    *   [[WipKeyResolver.refresh]] does not fetch more often than this, so unknown `kid`s cannot make the AS hammer the
    *   WIP
    */
  def http[F[_]: Async](
      client: Client[F],
      ttl: FiniteDuration = 10.minutes,
      minRefreshInterval: FiniteDuration = 30.seconds,
      maxBodyBytes: ByteLimit = ByteLimit(512 * 1024)
  ): F[WipKeyResolver[F]] =
    Ref.of[F, Map[RegistrationId, Cached]](Map.empty).map { cache =>
      new HttpWipKeyResolver[F](client, cache, ttl, minRefreshInterval, maxBodyBytes)
    }

  private[wag] final case class Cached(keys: VerificationKeys, fetchedAt: Instant)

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
    ttl: FiniteDuration,
    minRefreshInterval: FiniteDuration,
    maxBodyBytes: ByteLimit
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

  private def cached(reg: WipRegistration, maxAge: FiniteDuration): F[Either[String, VerificationKeys]] =
    for {
      now    <- Clock[F].realTimeInstant
      entry  <- cache.get.map(_.get(reg.id))
      result <- entry match {
        case Some(c) if c.fetchedAt.plusMillis(maxAge.toMillis).isAfter(now) => c.keys.asRight[String].pure[F]
        case _                                                               =>
          fetch(reg).flatTap {
            case Right(keys) => cache.update(_.updated(reg.id, Cached(keys, now)))
            case Left(_)     => Async[F].unit
          }
      }
    } yield result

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
      json <- parseJson(body).leftMap(e => s"issuer metadata is not JSON: ${e.getMessage}")
      iss  <- json.hcursor.get[String]("issuer").leftMap(_ => "issuer metadata has no issuer")
      _    <- Either.cond(iss == issuer, (), s"metadata issuer $iss differs from registered $issuer")
      raw  <- json.hcursor.get[String]("jwks_uri").leftMap(_ => "issuer metadata has no jwks_uri")
      uri  <- HttpsUrl.either(raw).leftMap(e => s"jwks_uri $raw: $e")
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
        client
          .run(req)
          .use { resp =>
            if (resp.status.code != 200) s"GET $url returned ${resp.status.code}".asLeft[String].pure[F]
            else
              resp.body.take(maxBodyBytes + 1L).compile.to(Array).map { bytes =>
                if (bytes.length > maxBodyBytes) s"GET $url: response too large".asLeft[String]
                else new String(bytes, "UTF-8").asRight[String]
              }
          }
          .handleError(e => s"GET $url failed: ${e.getMessage}".asLeft[String])
    }
}
