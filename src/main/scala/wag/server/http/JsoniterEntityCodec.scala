package wag.server.http

import cats.data.EitherT
import cats.effect.Concurrent
import cats.syntax.all.*
import com.github.plokhotnyuk.jsoniter_scala.core.*
import fs2.Chunk
import org.http4s.headers.`Content-Type`
import org.http4s.{EntityDecoder, EntityEncoder, MalformedMessageBodyFailure, MediaType}

/** http4s bodies as `application/json` for any type with a jsoniter-scala codec, read and written as bytes. Named after
  * http4s-circe's `CirceEntityCodec`; use it with `import JsoniterEntityCodec.given`.
  */
private[http] object JsoniterEntityCodec {

  // The error may be shown or logged, and the body is the sender's: no dump of it.
  private val readerConfig = ReaderConfig.withAppendHexDumpToParseException(false)

  given jsoniterEntityEncoder[F[_], A: JsonValueCodec]: EntityEncoder[F, A] =
    EntityEncoder.simple[F, A](`Content-Type`(MediaType.application.json))(a => Chunk.array(writeToArray(a)))

  /** Refuses a body that is not `application/json`, even where http4s would not check (`as`, `attemptAs`): a browser
    * can send `text/plain` to another site without asking first, but not `application/json`. JSON that does not fit `A`
    * fails as malformed (a 400). It reads the whole body into memory, so limit its size, e.g. with http4s's
    * `EntityLimiter`.
    */
  given jsoniterEntityDecoder[F[_]: Concurrent, A: JsonValueCodec]: EntityDecoder[F, A] = {
    val read = EntityDecoder.decodeBy[F, A](MediaType.application.json) { media =>
      EitherT(media.body.compile.to(Array).map { bytes =>
        Either
          .catchOnly[JsonReaderException](readFromArray[A](bytes, readerConfig))
          .leftMap(e => MalformedMessageBodyFailure("Invalid JSON", Some(e)))
      })
    }
    EntityDecoder.decodeBy[F, A](MediaType.application.json)(read.decode(_, strict = true))
  }
}
