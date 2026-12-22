package wag.zio.server.http

import java.net.URLDecoder
import java.nio.charset.Charset
import scala.util.Try

/** Decodes an `application/x-www-form-urlencoded` body.
  *
  * Every value of a repeated parameter is kept, because RFC 6749 section 3.2 has them refused: a decoder that keeps one
  * value, or joins them, would hide the repetition from [[wag.server.token.TokenRequest.fromForm]]. Only `&` separates
  * parameters; `;` is part of a value.
  */
private[http] object FormBody {

  /** None if a percent escape is broken. */
  def decode(body: String, charset: Charset): Option[Map[String, List[String]]] =
    Try {
      body
        .split('&')
        .toList
        .filter(_.nonEmpty)
        .map { pair =>
          val (name, value) = pair.span(_ != '=')
          (URLDecoder.decode(name, charset), URLDecoder.decode(value.drop(1), charset))
        }
        .groupMap(_._1)(_._2)
    }.toOption
}
