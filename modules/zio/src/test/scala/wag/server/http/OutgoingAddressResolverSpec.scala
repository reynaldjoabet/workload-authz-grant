package wag.server.http

import scala.concurrent.duration.SECONDS
import zio.http.netty.NettyConfig
import zio.http.{Client, ClientSSLConfig, DnsResolver}
import zio.test.{Spec, TestAspect, ZIOSpecDefault, assertTrue}
import zio.{ZIO, ZLayer}

import wag.model.*

object OutgoingAddressResolverSpec extends ZIOSpecDefault {

  def spec: Spec[Any, Any] = suite("OutgoingAddressResolver")(
    test("gives the addresses of a host that may be called") {
      ZIO
        .serviceWithZIO[DnsResolver](_.resolve("8.8.8.8"))
        .map(r => assertTrue(r.map(_.getHostAddress).toList == List("8.8.8.8")))
    },
    test("a client that has it calls no address inside, by name or by number") {
      val inside = List(
        HttpsUrl("https://localhost/"),
        HttpsUrl("https://127.0.0.1/"),
        HttpsUrl("https://[::1]/"),
        HttpsUrl("https://169.254.169.254/")
      )
      for {
        client  <- ZIO.service[Client]
        answers <- ZIO.foreach(inside)(
          CommonHttpClient(client).getJson(_, ByteLimit(10), PositiveDuration(30, SECONDS)).either
        )
      } yield assertTrue(answers.forall(_.left.exists(_.contains("loopback, link-local or reserved"))))
    }.provideSome[DnsResolver](
      ZLayer.succeed(Client.Config.default.ssl(ClientSSLConfig.FromSystemTrustStore)),
      ZLayer.succeed(NettyConfig.defaultWithFastShutdown),
      Client.live
    )
  ).provide(OutgoingAddressResolver.layer(OutgoingAddresses.PublicOnly)) @@ TestAspect.withLiveClock
}
