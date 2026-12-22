package wag.server.http

import scala.concurrent.duration.SECONDS
import zio.http.{Client, Header, Request, Response, Status, TestClient}
import zio.test.{Spec, TestClock, ZIOSpecDefault, assertTrue}
import zio.{UIO, ZIO, durationInt}

import wag.model.*

object CommonHttpClientSpec extends ZIOSpecDefault {

  private val url     = HttpsUrl("https://platform.example/jwks")
  private val limit   = ByteLimit(10)
  private val timeout = PositiveDuration(5, SECONDS)

  /** What `getJson` gives when the server answers like this. */
  private def get(
      answer: Request => UIO[Response],
      maxBodyBytes: ByteLimit = limit
  ): ZIO[TestClient & Client, Nothing, Either[String, String]] =
    for {
      server <- ZIO.service[TestClient]
      _      <- server.setFallbackHandler(answer)
      client <- ZIO.service[Client]
      result <- CommonHttpClient(client).getJson(url, maxBodyBytes, timeout).either
    } yield result

  def spec: Spec[Any, Any] = suite("CommonHttpClient")(
    test("a 200 gives the body, up to exactly the limit") {
      get(_ => ZIO.succeed(Response.text("0123456789"))).map(r => assertTrue(r == Right("0123456789")))
    },
    test("JSON is asked for") {
      get(
        req => ZIO.succeed(Response.text(req.header(Header.Accept).fold("none")(_.renderedValue))),
        maxBodyBytes = ByteLimit(100)
      ).map(r => assertTrue(r == Right("application/json")))
    },
    test("a body over the limit is refused") {
      get(_ => ZIO.succeed(Response.text("0123456789a")))
        .map(r => assertTrue(r == Left(s"GET $url: response too large")))
    },
    test("any status but 200 is a failure") {
      get(_ => ZIO.succeed(Response.status(Status.NoContent))).map(r => assertTrue(r == Left(s"GET $url returned 204")))
    },
    test("a server that does not answer times out") {
      for {
        fiber  <- get(_ => ZIO.never).fork
        _      <- TestClock.adjust(5.seconds)
        result <- fiber.join
      } yield assertTrue(result.left.exists(_.contains("timed out")))
    }
  ).provide(TestClient.layer)
}
