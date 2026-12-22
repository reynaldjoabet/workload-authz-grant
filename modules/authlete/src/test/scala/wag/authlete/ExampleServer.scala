package wag.authlete

import zio.http.netty.NettyConfig
import zio.http.{Client, ClientSSLConfig, DnsResolver, Server}
import zio.{Layer, ZIO, ZIOAppDefault, ZLayer}

import wag.authlete.http.AuthleteTokenRoutes
import wag.authlete.token.{TokenRequestHandler, TokenRequestHandlerSpi}

/** The example in docs/wag-in-authlete.md. It needs an Authlete server, so no test runs it: this checks that it
  * compiles.
  */
object ExampleServer extends ZIOAppDefault {

  // Client.default accepts any TLS certificate; this one checks them.
  val verifyingClient: Layer[Throwable, Client] =
    (ZLayer.succeed(Client.Config.default.ssl(ClientSSLConfig.FromSystemTrustStore)) ++
      ZLayer.succeed(NettyConfig.defaultWithFastShutdown) ++
      DnsResolver.default) >>> Client.live

  def run: ZIO[Any, Any, Any] =
    Server
      .serve(AuthleteTokenRoutes())
      .provide(
        Server.default, // configure TLS here, or in a proxy in front of it
        TokenRequestHandler.layer,
        TokenRequestHandlerSpi.none, // enough for WAG: Authlete issues the token
        AuthleteClient.http,
        AuthleteConfig.layer, // AUTHLETE_BASE_URL, AUTHLETE_SERVICE_ID, AUTHLETE_ACCESS_TOKEN
        verifyingClient
      )
}
