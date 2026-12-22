package wag.model

import com.github.plokhotnyuk.jsoniter_scala.core.*
import com.github.plokhotnyuk.jsoniter_scala.macros.*
import io.github.iltotore.iron.jsoniter.given

/** The metadata a WIP publishes about itself (RFC 8414 or OIDC Discovery): the two fields that WAG needs.
  *
  * The codec checks both URLs, so an AS that reads this refuses a document in which either is bad. It needs both.
  */
final case class IssuerMetadata(issuer: IssuerId, jwksUri: HttpsUrl) derives CanEqual

object IssuerMetadata {
  given codec: JsonValueCodec[IssuerMetadata] =
    JsonCodecMaker.make(CodecMakerConfig.withFieldNameMapper(JsonCodecMaker.enforce_snake_case))

  // The message may end up in an OAuth error, so it must not contain a dump of the body.
  private val readerConfig = ReaderConfig.withAppendHexDumpToParseException(false)

  def parse(json: String): Either[String, IssuerMetadata] =
    try Right(readFromString[IssuerMetadata](json, readerConfig))
    catch { case e: JsonReaderException => Left(e.getMessage) }
}
