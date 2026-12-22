package wag.server.http

import java.nio.charset.StandardCharsets.UTF_8
import zio.http.{Body, Client, Header, Headers, MediaType, Request, Response, Status, URL}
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
  def getJson(
      url: HttpsUrl,
      maxBodyBytes: ByteLimit,
      timeout: PositiveDuration,
      headers: Headers = Headers.empty
  ): IO[String, String] =
    within(s"GET $url", timeout) {
      parsed(url).flatMap { target =>
        exchange(s"GET $url", Request.get(target).addHeaders(headers), maxBodyBytes)(_.code == 200)
          .retry(ClosedConnectionRetry.schedule)
      }
    }

  /** POSTs a JSON document and returns the body of the answer. Any status outside 200 to 299 is a failure. It is never
    * sent again: the server may have acted on it before the connection closed.
    */
  def postJson(
      url: HttpsUrl,
      body: String,
      maxBodyBytes: ByteLimit,
      timeout: PositiveDuration,
      headers: Headers = Headers.empty
  ): IO[String, String] =
    within(s"POST $url", timeout) {
      parsed(url).flatMap { target =>
        val request = Request
          .post(target, Body.fromString(body))
          .addHeaders(headers)
          .addHeader(Header.ContentType(MediaType.application.json))
        exchange(s"POST $url", request, maxBodyBytes)(_.isSuccess)
      }
    }

  private def parsed(url: HttpsUrl): IO[String, URL] =
    ZIO.fromEither(URL.decode(url)).mapError(e => s"bad URL $url: ${e.getMessage}")

  private def exchange(call: String, request: Request, maxBodyBytes: ByteLimit)(
      accepted: Status => Boolean
  ): IO[String | Throwable, String] =
    // The scope ends with the block, so a response that is refused is not read any further.
    ZIO.scoped {
      client(request.addHeader(Header.Accept(MediaType.application.json))).flatMap { response =>
        if (accepted(response.status)) read(call, maxBodyBytes, response)
        else ZIO.fail(s"$call returned ${response.status.code}")
      }
    }

  private def within(call: String, timeout: PositiveDuration)(
      result: IO[String | Throwable, String]
  ): IO[String, String] =
    result
      .mapError {
        case message: String => message
        case e: Throwable    => s"$call failed: ${e.getMessage}"
      }
      // zio-http can take seconds to give up a connection it is still opening; the caller does not wait for that.
      .disconnect
      .timeoutFail(s"$call timed out after $timeout")(Duration.fromScala(timeout))

  private def read(call: String, maxBodyBytes: ByteLimit, response: Response): IO[String | Throwable, String] =
    response.body.asStream.take(maxBodyBytes + 1L).runCollect.flatMap { bytes =>
      if (bytes.length > maxBodyBytes) ZIO.fail(s"$call: response too large")
      else ZIO.succeed(String(bytes.toArray, UTF_8))
    }
}
