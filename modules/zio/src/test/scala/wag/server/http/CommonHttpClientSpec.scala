package wag.server.http

import java.io.IOException
import java.nio.channels.ClosedChannelException
import scala.concurrent.duration.SECONDS
import zio.http.*
import zio.test.{Spec, TestClock, ZIOSpecDefault, assertTrue}
import zio.{Ref, Scope, Task, Trace, UIO, ZIO, durationInt}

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
  ).provide(TestClient.layer) + suite("a closed connection")(
    test("the request is sent again, at most twice, and not after another failure") {
      for {
        once    <- tries(ClosedChannelException(), 1)
        always  <- tries(ClosedChannelException(), 100)
        another <- tries(IOException("No route to host"), 1)
      } yield assertTrue(once == (true, 2), always == (false, 3), another == (false, 1))
    },
    test("a POST is never sent again") {
      for {
        sent <- Ref.make(0)
        client = ZClient.fromDriver(answering(sent.update(_ + 1) *> ZIO.fail(ClosedChannelException())))
        result <- CommonHttpClient(client).postJson(url, "{}", limit, timeout).either
        n      <- sent.get
      } yield assertTrue(result.isLeft, n == 1)
    }
  )

  /** Whether `getJson` succeeds when the first `failures` tries fail like this, and how many it made. */
  private def tries(failure: Throwable, failures: Int): UIO[(Boolean, Int)] =
    for {
      sent <- Ref.make(0)
      client = ZClient.fromDriver(answering {
        sent.updateAndGet(_ + 1).flatMap(n => ZIO.fail(failure).when(n <= failures).as(Response.ok))
      })
      result <- CommonHttpClient(client).getJson(url, limit, timeout).either
      n      <- sent.get
    } yield (result.isRight, n)

  /** A client driver that gives every request this answer. */
  private def answering(answer: Task[Response]): ZClient.Driver[Any, Scope, Throwable] =
    new ZClient.Driver[Any, Scope, Throwable] {
      def request(
          version: Version,
          method: Method,
          url: URL,
          headers: Headers,
          body: Body,
          sslConfig: Option[ClientSSLConfig],
          proxy: Option[Proxy]
      )(implicit trace: Trace): ZIO[Scope, Throwable, Response] = answer

      def socket[Env1](version: Version, url: URL, headers: Headers, app: WebSocketApp[Env1])(implicit
          trace: Trace,
          ev: Scope =:= Scope
      ): ZIO[Env1 & Scope, Throwable, Response] = ZIO.fail(UnsupportedOperationException("no WebSockets here"))
    }
}
