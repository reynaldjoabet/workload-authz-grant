package wag.server.http

import cats.effect.{IO, Ref}
import cats.syntax.all.*
import munit.CatsEffectSuite
import org.http4s.client.Client
import org.http4s.{HttpApp, Response}
import scala.concurrent.duration.SECONDS

import wag.model.*

class OutgoingAddressMiddlewareSuite extends CatsEffectSuite {

  private def get(client: Client[IO], url: HttpsUrl): IO[Either[String, String]] =
    CommonHttpClient[IO](client).getJson(url, ByteLimit(10), PositiveDuration(30, SECONDS))

  test("an address inside is refused before anything is sent, by name or by number; others are called") {
    Ref.of[IO, Int](0).flatMap { calls =>
      val server = Client.fromHttpApp(HttpApp[IO](_ => calls.update(_ + 1).as(Response[IO]().withEntity("{}"))))
      val client = OutgoingAddressMiddleware[IO](OutgoingAddresses.PublicOnly)(server)
      val inside = List(
        HttpsUrl("https://localhost/"),
        HttpsUrl("https://127.0.0.1/"),
        HttpsUrl("https://[::1]/"),
        HttpsUrl("https://169.254.169.254/")
      )
      for {
        refused <- inside.traverse(get(client, _))
        before  <- calls.get
        allowed <- get(client, HttpsUrl("https://8.8.8.8/"))
      } yield {
        refused.foreach(r => assert(r.left.exists(_.contains("loopback, link-local or reserved")), r))
        assertEquals(before, 0)
        assertEquals(allowed, Right("{}"))
      }
    }
  }
}
