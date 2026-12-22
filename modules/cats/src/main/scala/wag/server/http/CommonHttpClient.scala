package wag.server.http

import cats.effect.Async
import cats.syntax.all.*
import org.http4s.client.Client
import org.http4s.headers.Accept
import org.http4s.{MediaType, Method, Request, Uri}

import wag.model.*

/** Requests to other parties, over the http4s client the application provides. Every call has a size limit and a
  * timeout, and every failure to get an answer comes back as a message. Redirects are followed only if `client` does
  * so.
  */
private[wag] final class CommonHttpClient[F[_]: Async](client: Client[F]) {

  /** GETs a JSON document and returns its body. Any status but 200 is a failure. */
  def getJson(url: HttpsUrl, maxBodyBytes: ByteLimit, timeout: PositiveDuration): F[Either[String, String]] =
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
            timeout,
            s"GET $url timed out after $timeout".asLeft[String].pure[F]
          )
          .handleError(e => s"GET $url failed: ${e.getMessage}".asLeft[String])
    }
}
