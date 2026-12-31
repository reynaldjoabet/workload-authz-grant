package wag.server.http

import com.github.plokhotnyuk.jsoniter_scala.core.*
import com.github.plokhotnyuk.jsoniter_scala.macros.*
import scala.concurrent.duration.FiniteDuration

import wag.model.Scope
import wag.server.token.{OAuthError, TokenResponse}

/** A successful token response as it is sent (RFC 6749 section 5.1). It holds the token itself, so it is never printed.
  */
private[wag] final case class TokenBody(accessToken: String, tokenType: String, expiresIn: Long, scope: String) {
  override def toString: String = s"TokenBody(<redacted>, $tokenType, $expiresIn, $scope)"
}

private[wag] object TokenBody {
  given codec: JsonValueCodec[TokenBody] =
    JsonCodecMaker.make(CodecMakerConfig.withFieldNameMapper(JsonCodecMaker.enforce_snake_case))

  def from(t: TokenResponse): TokenBody =
    TokenBody(t.accessToken.value, t.tokenType, t.expiresIn, Scope.render(t.scope))
}

/** An error response as it is sent (RFC 6749 section 5.2). */
private[wag] final case class ErrorBody(error: String, errorDescription: String, errorUri: Option[String])

private[wag] object ErrorBody {
  given codec: JsonValueCodec[ErrorBody] =
    JsonCodecMaker.make(CodecMakerConfig.withFieldNameMapper(JsonCodecMaker.enforce_snake_case))

  def from(e: OAuthError): ErrorBody =
    ErrorBody(e.error.value, replaceDisallowedChars(shorten(e.description)), e.uri)

  /** Longest `error_description` sent. A description can quote parts of the request, which may be large. */
  val MaxDescriptionLength: Int = 512

  private def shorten(s: String): String =
    if (s.length <= MaxDescriptionLength) s else s.take(MaxDescriptionLength - 3) + "..."

  /** RFC 6749 section 5.2: `error_description` MUST NOT include characters outside %x20-21 / %x23-5B / %x5D-7E. A
    * description can quote the assertion, so the others, `"` and `\\` included, are written as '?'. That also keeps
    * half a surrogate pair, on which jsoniter throws, out of the JSON.
    */
  private def replaceDisallowedChars(s: String): String =
    s.map(c => if (c >= 0x20 && c <= 0x7e && c != '"' && c != '\\') c else '?')
}

private[wag] object TokenEndpointHeaders {

  /** RFC 6749 section 5.1: token responses MUST NOT be cached. Pragma is for HTTP/1.0 caches. */
  val NoStore: List[(String, String)] = List("Cache-Control" -> "no-store", "Pragma" -> "no-cache")

  /** RFC 9110 section 10.2.3: whole seconds, rounded up so the client never comes back early. */
  def retryAfterSeconds(d: FiniteDuration): Long = math.max(1L, (d.toMillis + 999) / 1000)
}
