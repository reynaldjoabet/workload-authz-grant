package wag.server.registration

import com.nimbusds.jose.jwk.JWKSet
import java.net.URI
import scala.util.Try

import wag.model.*

/** The documents a WIP publishes: where they are, and what they must say to be believed (section 6.1). */
private[wag] object WipKeyDocuments {

  /** RFC 8414 section 3: the well-known segment goes between the host and the issuer's path, from which "any
    * terminating '/' MUST be removed".
    */
  def rfc8414MetadataUrl(issuer: IssuerId): HttpsUrl = {
    val uri  = URI(issuer)
    val path = Option(uri.getRawPath).getOrElse("").reverse.dropWhile(_ == '/').reverse
    // An IssuerId is an https URL without query or fragment, so adding to its path keeps it an HttpsUrl.
    HttpsUrl.assume(s"https://${uri.getRawAuthority}/.well-known/oauth-authorization-server$path")
  }

  /** OpenID Connect Discovery: the well-known segment is appended to the issuer. */
  def oidcMetadataUrl(issuer: IssuerId): HttpsUrl =
    HttpsUrl.assume(issuer.stripSuffix("/") + "/.well-known/openid-configuration")

  /** The metadata `issuer` MUST be identical to the registered issuer id (RFC 8414 section 3.3). */
  def jwksUriFromMetadata(issuer: IssuerId, body: String): Either[String, HttpsUrl] =
    for {
      metadata <- IssuerMetadata.parse(body).left.map(e => s"issuer metadata does not parse: $e")
      _        <- Either.cond(
        metadata.issuer == issuer,
        (),
        s"metadata issuer ${metadata.issuer} differs from registered $issuer"
      )
    } yield metadata.jwksUri

  /** The usable keys of a JWK Set, and how many weak ones were left out. */
  def parseJwks(url: HttpsUrl, body: String): Either[String, (keys: VerificationKeys, weak: Int)] =
    for {
      set  <- Try(JWKSet.parse(body)).toEither.left.map(e => s"JWK Set at $url does not parse: ${e.getMessage}")
      keys <- VerificationKeys.dropWeak(set).left.map(e => s"JWK Set at $url: $e")
    } yield (keys = keys, weak = set.getKeys.size - keys.getKeys.size)
}
