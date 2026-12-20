package wag.server.http

import cats.data.EitherT
import cats.effect.Concurrent
import cats.syntax.all.*
import com.github.plokhotnyuk.jsoniter_scala.core.*
import fs2.Chunk
import org.http4s.headers.{`Content-Length`, `Content-Type`}
import org.http4s.{
  DecodeFailure,
  EntityDecoder,
  EntityEncoder,
  HttpVersion,
  MalformedMessageBodyFailure,
  MediaType,
  Response,
  Status
}

import wag.model.ByteLimit

/** http4s bodies as `application/json` for any type with a jsoniter-scala codec, read and written as bytes. Named after
  * http4s-circe's `CirceEntityCodec`; use it with `import JsoniterEntityCodec.given`.
  *
  * Bodies are read whole, under a size limit, rather than streamed into the parser: jsoniter-scala parses from a byte
  * array or a blocking `InputStream`, and bridging an http4s body to the latter ties up a thread per request.
  */
private[http] object JsoniterEntityCodec {

  /** The largest body the given decoder reads; use [[decoder]] for another limit. */
  val DefaultMaxBodyBytes: ByteLimit = ByteLimit(1024 * 1024)

  // The error may be shown or logged, and the body is the sender's: no dump of it.
  private val readerConfig = ReaderConfig.withAppendHexDumpToParseException(false)

  given jsoniterEntityEncoder[F[_], A: JsonValueCodec]: EntityEncoder[F, A] =
    EntityEncoder.simple[F, A](`Content-Type`(MediaType.application.json))(a => Chunk.array(writeToArray(a)))

  given jsoniterEntityDecoder[F[_]: Concurrent, A: JsonValueCodec]: EntityDecoder[F, A] =
    decoder(DefaultMaxBodyBytes)

  /** Refuses a body that is not `application/json`, even where http4s would not check (`as`, `attemptAs`): a browser
    * can send `text/plain` to another site without asking first, but not `application/json`.
    *
    * A body over `maxBodyBytes` fails with [[BodyTooLarge]] (413): at once if its `Content-Length` says so, otherwise
    * as soon as one byte too many has arrived, so the rest is never read. JSON that does not fit `A` fails as malformed
    * (400).
    */
  def decoder[F[_]: Concurrent, A: JsonValueCodec](maxBodyBytes: ByteLimit): EntityDecoder[F, A] = {
    val read = EntityDecoder.decodeBy[F, A](MediaType.application.json) { media =>
      if (media.headers.get[`Content-Length`].exists(_.length > maxBodyBytes))
        EitherT.leftT[F, A](BodyTooLarge(maxBodyBytes): DecodeFailure)
      else
        EitherT(media.body.take(maxBodyBytes + 1L).compile.to(Array).map { bytes =>
          if (bytes.length > maxBodyBytes) Left(BodyTooLarge(maxBodyBytes))
          else
            Either
              .catchOnly[JsonReaderException](readFromArray[A](bytes, readerConfig))
              .leftMap(e => MalformedMessageBodyFailure("Invalid JSON", Some(e)))
        })
    }
    EntityDecoder.decodeBy[F, A](MediaType.application.json)(read.decode(_, strict = true))
  }

  /** A body over the decoder's limit. */
  final case class BodyTooLarge(maxBodyBytes: Int) extends DecodeFailure {
    def message: String                                             = s"request body is larger than $maxBodyBytes bytes"
    def cause: Option[Throwable]                                    = None
    def toHttpResponse[F[_]](httpVersion: HttpVersion): Response[F] =
      Response[F](Status.PayloadTooLarge, httpVersion).withEntity(message)
  }
}
