package wag.zio.server.http

import com.github.plokhotnyuk.jsoniter_scala.core.*
import java.nio.charset.StandardCharsets.UTF_8
import zio.http.{Body, Handler, Header, Headers, MediaType, Method, Request, Response, Routes, Status, handler}
import zio.{Chunk, IO, ZIO}

import wag.model.ByteLimit
import wag.server.http.{ErrorBody, TokenBody, TokenEndpointHeaders}
import wag.server.metadata.AuthorizationServerMetadata
import wag.server.token.{OAuthError, TokenResponse}
import wag.zio.server.token.TokenEndpoint

/** `POST /token` and `GET /.well-known/oauth-authorization-server`.
  *
  * Serve it over TLS: the token request and response both carry bearer credentials (RFC 6749 section 1.6).
  */
object AuthorizationServerRoutes {

  private val FormMediaType = "application/x-www-form-urlencoded"

  /** @param maxBodyBytes
    *   the largest token request body accepted; a larger one is refused with 413. By default a zio-http server collects
    *   the whole body first and has a limit of its own (100 KiB). With `Server.Config.enableRequestStreaming` the rest
    *   of a body that is too large is not read.
    */
  def apply(
      metadata: AuthorizationServerMetadata,
      maxBodyBytes: ByteLimit = ByteLimit(64 * 1024)
  ): Routes[TokenEndpoint, Nothing] =
    Routes(
      Method.POST / "token" -> handler { (request: Request) =>
        readForm(request, maxBodyBytes)
          .flatMap(form => ZIO.serviceWithZIO[TokenEndpoint](_.handle(form)))
          .fold(error, success)
      },
      Method.GET / ".well-known" / "oauth-authorization-server" -> Handler.succeed(json(Status.Ok, metadata))
    )

  private def readForm(request: Request, maxBodyBytes: ByteLimit): IO[OAuthError, Map[String, List[String]]] =
    // RFC 6749 section 3.2: the parameters are sent as application/x-www-form-urlencoded.
    if (!isForm(request)) ZIO.fail(OAuthError.invalidRequest(s"body must be $FormMediaType"))
    else
      for {
        bytes <- request.body.asStream
          .take(maxBodyBytes + 1L)
          .runCollect
          .orElseFail(OAuthError.invalidRequest("body could not be read"))
        _ <- ZIO
          .fail(OAuthError.invalidRequest("request body is too large").copy(status = 413))
          .when(bytes.length > maxBodyBytes)
        charset = request.header(Header.ContentType).flatMap(_.charset).getOrElse(UTF_8)
        form <- ZIO
          .fromOption(FormBody.decode(String(bytes.toArray, charset), charset))
          .orElseFail(OAuthError.invalidRequest("body is not a valid form"))
      } yield form

  /** Reads the header itself: media types are case-insensitive (RFC 9110 section 8.3.1), and zio-http's parser is not.
    */
  private def isForm(request: Request): Boolean =
    request.headers.get("Content-Type").exists(_.takeWhile(_ != ';').trim.equalsIgnoreCase(FormMediaType))

  private val noStore = Headers.fromIterable(TokenEndpointHeaders.NoStore.map { case (name, value) =>
    Header.Custom(name, value)
  })

  private def success(t: TokenResponse): Response = json(Status.Ok, TokenBody.from(t)).addHeaders(noStore)

  private def error(e: OAuthError): Response = {
    val response = json(Status.fromInt(e.status), ErrorBody.from(e)).addHeaders(noStore)
    e.retryAfter.fold(response) { d =>
      response.addHeader(Header.Custom("Retry-After", TokenEndpointHeaders.retryAfterSeconds(d).toString))
    }
  }

  private def json[A: JsonValueCodec](status: Status, body: A): Response =
    Response(
      status,
      Headers(Header.ContentType(MediaType.application.json)),
      Body.fromChunk(Chunk.fromArray(writeToArray(body)))
    )
}
