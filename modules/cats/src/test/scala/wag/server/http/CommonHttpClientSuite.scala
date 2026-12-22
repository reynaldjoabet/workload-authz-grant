package wag.server.http

import cats.effect.IO
import munit.CatsEffectSuite
import org.http4s.client.Client
import org.http4s.{HttpApp, Request, Response, Status}
import org.typelevel.ci.CIStringSyntax
import scala.concurrent.duration.*

import wag.model.*

class CommonHttpClientSuite extends CatsEffectSuite {

  private val url     = HttpsUrl("https://platform.example/jwks")
  private val limit   = ByteLimit(10)
  private val timeout = PositiveDuration(50, MILLISECONDS)
  private val patient = PositiveDuration(30, SECONDS)

  private def on(answer: Request[IO] => IO[Response[IO]]) =
    CommonHttpClient[IO](Client.fromHttpApp(HttpApp[IO](answer)))

  private def answering(status: Status, body: String) =
    on(_ => IO.pure(Response[IO](status).withEntity(body)))

  test("a 200 gives the body, up to exactly the limit") {
    answering(Status.Ok, "0123456789").getJson(url, limit, patient).assertEquals(Right("0123456789"))
  }

  test("JSON is asked for") {
    on(req => IO.pure(Response[IO]().withEntity(req.headers.get(ci"Accept").fold("none")(_.head.value))))
      .getJson(url, ByteLimit(100), patient)
      .assertEquals(Right("application/json"))
  }

  test("a body over the limit is refused") {
    answering(Status.Ok, "0123456789a").getJson(url, limit, patient).assertEquals(Left(s"GET $url: response too large"))
  }

  test("any status but 200 is a failure") {
    answering(Status.NoContent, "").getJson(url, limit, patient).assertEquals(Left(s"GET $url returned 204"))
  }

  test("a server that does not answer times out") {
    on(_ => IO.never).getJson(url, limit, timeout).map(r => assert(r.left.exists(_.contains("timed out")), r.toString))
  }

  test("a network error is a message, not an exception") {
    on(_ => IO.raiseError(java.io.IOException("connection reset")))
      .getJson(url, limit, patient)
      .assertEquals(Left(s"GET $url failed: connection reset"))
  }
}
