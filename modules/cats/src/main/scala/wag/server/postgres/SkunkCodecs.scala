package wag.server.postgres

import java.time.{Instant, ZoneOffset}
import skunk.Codec
import skunk.codec.all.{int4, text, timestamptz}

/** The plain codecs that iron-skunk builds the ones for refined types on. */
private[wag] object SkunkCodecs {
  given Codec[String] = text
  given Codec[Int]    = int4

  /** The codec of `T`, for use in a query. */
  def column[T](using codec: Codec[T]): Codec[T] = codec

  val instant: Codec[Instant] = timestamptz.imap(_.toInstant)(_.atOffset(ZoneOffset.UTC))
}
