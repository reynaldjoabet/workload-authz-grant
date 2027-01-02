package wag.authlete.http

import com.authlete.common.dto.TokenRequest
import zio.ZIO
import zio.http.{Body, Headers, Request, Response, URL}
import zio.test.{Spec, ZIOSpecDefault, assertTrue}

import wag.authlete.{AuthleteApi, StubAuthleteClient}
import wag.authlete.token.{TokenRequestHandler, TokenRequestHandlerSpi}
import wag.model.ByteLimit

object AuthleteTokenRoutesSpec extends ZIOSpecDefault {

  private val grant = "urn%3Aietf%3Aparams%3Aoauth%3Agrant-type%3Ajwt-bearer"

  private def post(body: String, contentType: String = "application/x-www-form-urlencoded"): Request =
    Request.post(URL.root / "token", Body.fromString(body)).addHeader("Content-Type", contentType)

  private def run(request: Request): ZIO[TokenRequestHandler, Nothing, Response] =
    ZIO.scoped[TokenRequestHandler](AuthleteTokenRoutes(ByteLimit(1000)).runZIO(request))

  private def sent: ZIO[StubAuthleteClient, Nothing, List[TokenRequest]] =
    ZIO.serviceWithZIO[StubAuthleteClient](_.requests).map(_.collect { case (request = t: TokenRequest) => t })

  def spec: Spec[Any, Any] = suite("AuthleteTokenRoutes")(
    test("a WAG request gets Authlete's token, with nothing but the form") {
      for {
        response <- run(post(s"grant_type=$grant&assertion=a.b.c&resource=https%3A%2F%2Fapi.saas.example%2F"))
        body     <- response.body.asString
        requests <- sent
        params = requests.flatMap(_.getParameters.split('&').toList).toSet
      } yield assertTrue(
        response.status.code == 200,
        body == """{"access_token":"at-1","token_type":"Bearer"}""",
        params == Set(s"grant_type=$grant", "assertion=a.b.c", "resource=https%3A%2F%2Fapi.saas.example%2F"),
        requests.forall(r => Option(r.getClientId).isEmpty && Option(r.getClientCertificate).isEmpty)
      )
    },
    test("the headers for client authentication and DPoP are passed on") {
      // Not addHeader(name, value): zio-http would turn the name DPoP into dpo-p.
      val headers = Headers(
        "Authorization"                -> "Basic YzpzOnQ=", // c:s:t
        "DPoP"                         -> "proof",
        "OAuth-Client-Attestation"     -> "attestation",
        "OAuth-Client-Attestation-PoP" -> "pop"
      )
      val request = post("grant_type=refresh_token").addHeaders(headers)
      (run(request) *> sent).map { requests =>
        assertTrue(
          requests.map(_.getClientId) == List("c"),
          requests.map(_.getClientSecret) == List("s:t"),
          requests.map(_.getDpop) == List("proof"),
          requests.map(_.getOauthClientAttestation) == List("attestation"),
          requests.map(_.getOauthClientAttestationPop) == List("pop")
        )
      }
    },
    test("duplicate or combined credential headers never reach Authlete") {
      val names = List("Authorization", "DPoP", "OAuth-Client-Attestation", "OAuth-Client-Attestation-PoP")
      for {
        responses <- ZIO.foreach(
          names.flatMap(name =>
            List(
              Headers(name -> "one", name.toLowerCase(java.util.Locale.ROOT) -> "two"),
              Headers(name -> "one, two")
            )
          )
        )(headers => run(post("a=b").addHeaders(headers)))
        requests <- sent
      } yield assertTrue(responses.forall(_.status.code == 400), requests.isEmpty)
    },
    test("a certificate in a header is not believed") {
      (run(post("a=b").addHeader("X-Ssl-Cert", "forged").addHeader("Client-Cert", "forged")) *> sent)
        .map(requests => assertTrue(requests.map(r => Option(r.getClientCertificate)) == List(None)))
    },
    test("a repeated parameter stays repeated, for Authlete to refuse") {
      (run(post("scope=a&scope=b")) *> sent).map(r => assertTrue(r.map(_.getParameters) == List("scope=a&scope=b")))
    },
    test("another content type is 400 and a body that is too large 413, without calling Authlete") {
      for {
        json     <- run(post("{}", "application/json"))
        large    <- run(post("a=" + "b" * 1000))
        requests <- sent
      } yield assertTrue(json.status.code == 400, large.status.code == 413, requests.isEmpty)
    }
  ).provide(
    StubAuthleteClient.layer(AuthleteApi.Token -> StubAuthleteClient.WagAccepted),
    TokenRequestHandlerSpi.none,
    TokenRequestHandler.layer
  )
}
