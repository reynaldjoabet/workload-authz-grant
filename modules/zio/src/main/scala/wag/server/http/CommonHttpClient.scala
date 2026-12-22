package wag.server.http

import java.nio.charset.StandardCharsets.UTF_8
import zio.http.{Client, Header, MediaType, Request, Response, URL}
import zio.{Duration, IO, ZIO}

import wag.model.*

/** Requests to other parties, over the zio-http client the application provides. Every call has a size limit and a
  * timeout, and every failure to get an answer is a message in the error channel. Redirects are followed, and TLS
  * certificates checked, only if `client` does so: `Client.default` accepts any certificate.
  */
private[wag] final class CommonHttpClient(client: Client) {

  /** GETs a JSON document and returns its body. Any status but 200 is a failure. If the server closed the connection
    * before it answered, the request is sent again; `timeout` is for all the tries together.
    */
  def getJson(url: HttpsUrl, maxBodyBytes: ByteLimit, timeout: PositiveDuration): IO[String, String] =
    ZIO.fromEither(URL.decode(url)).mapError(e => s"bad URL $url: ${e.getMessage}").flatMap { target =>
      val request = Request.get(target).addHeader(Header.Accept(MediaType.application.json))
      // The scope ends with the block, so a response that is refused is not read any further.
      ZIO
        .scoped(client(request).flatMap(read(url, maxBodyBytes, _)))
        .retry(ClosedConnectionRetry.schedule)
        .mapError {
          case message: String => message
          case e: Throwable    => s"GET $url failed: ${e.getMessage}"
        }
        // zio-http can take seconds to give up a connection it is still opening; the caller does not wait for that.
        .disconnect
        .timeoutFail(s"GET $url timed out after $timeout")(Duration.fromScala(timeout))
    }

  private def read(url: HttpsUrl, maxBodyBytes: ByteLimit, response: Response): IO[String | Throwable, String] =
    if (response.status.code != 200) ZIO.fail(s"GET $url returned ${response.status.code}")
    else
      response.body.asStream.take(maxBodyBytes + 1L).runCollect.flatMap { bytes =>
        if (bytes.length > maxBodyBytes) ZIO.fail(s"GET $url: response too large")
        else ZIO.succeed(String(bytes.toArray, UTF_8))
      }
}
