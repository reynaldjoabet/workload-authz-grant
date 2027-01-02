package wag.authlete.token

import com.authlete.common.dto.{Property, TokenFailRequest, TokenIssueRequest, TokenRequest, TokenResponse}
import java.util.Base64
import zio.http.{Headers, Response}
import zio.test.{Spec, TestAspect, ZIOSpecDefault, ZTestLogger, assertTrue}
import zio.{IO, Task, UIO, ZIO}

import wag.authlete.model.Subject
import wag.authlete.{AuthleteApi, AuthleteError, RequestOptions, StubAuthleteClient}

object TokenRequestHandlerSpec extends ZIOSpecDefault {

  private val form = "grant_type=urn%3Aietf%3Aparams%3Aoauth%3Agrant-type%3Ajwt-bearer&assertion=a.b.c"

  private val nothing: TokenRequestHandlerSpi = new TokenRequestHandlerSpi {}

  /** Supports everything, and says which method answered. */
  private val everything: TokenRequestHandlerSpi = new TokenRequestHandlerSpi {
    override def authenticateUser(username: String, password: String): UIO[Option[Subject]] =
      ZIO.succeed(Option.when(username == "ann" && password == "right")(Subject("user-1")))
    override def properties: UIO[List[Property]] = ZIO.succeed(List(Property("plan", "gold")))
    override def tokenExchange(r: TokenResponse, h: Headers): IO[AuthleteError, Option[Response]] =
      ZIO.some(Response.text("exchange"))
    override def jwtBearer(r: TokenResponse, h: Headers): IO[AuthleteError, Option[Response]] =
      ZIO.some(Response.text("jwt"))
    override def nativeSso(r: TokenResponse, h: Headers): IO[AuthleteError, Option[Response]] =
      ZIO.some(Response.text("sso"))
  }

  private final case class Outcome(status: Int, body: String, headers: Headers, client: StubAuthleteClient)

  private def run(
      spi: TokenRequestHandlerSpi,
      params: TokenRequestParams = TokenRequestParams(form),
      options: TokenRequestOptions = TokenRequestOptions()
  )(answers: (AuthleteApi, String)*): Task[Outcome] =
    (for {
      client   <- ZIO.service[StubAuthleteClient]
      handler  <- TokenRequestHandler.make(client, spi)
      response <- handler.handle(params, options)
      body     <- response.body.asString
    } yield Outcome(response.status.code, body, response.headers, client)).provide(StubAuthleteClient.layer(answers*))

  private def action(name: String, more: String = ""): (AuthleteApi, String) =
    AuthleteApi.Token -> s"""{"action":"$name","responseContent":"content"$more}"""

  private val wagGrant = suite("Workload Authorization Grant")(
    test("Authlete's response is returned as it is, with 200 and no-store") {
      run(everything)(AuthleteApi.Token -> StubAuthleteClient.WagAccepted).map { r =>
        assertTrue(
          r.status == 200,
          r.body == """{"access_token":"at-1","token_type":"Bearer"}""",
          r.headers.get("Content-Type") == Some("application/json;charset=UTF-8"),
          r.headers.get("Cache-Control") == Some("no-store"),
          r.headers.get("Pragma") == Some("no-cache")
        )
      }
    },
    test("an ordinary JWT grant goes to the application instead") {
      run(everything)(action("JWT_BEARER", ""","wagUsed":false""")).map(r => assertTrue(r.body == "jwt"))
    },
    test("without support for it, an ordinary JWT grant is refused") {
      run(nothing)(action("JWT_BEARER")).map { r =>
        assertTrue(r.status == 400, r.body == """{"error":"unsupported_grant_type"}""")
      }
    },
    test("the workload is logged, without line breaks") {
      val forged = StubAuthleteClient.WagAccepted.replace("agent/7f3d9as3", "agent/1\\nlevel=ERROR")
      for {
        _    <- run(nothing)(AuthleteApi.Token -> forged)
        logs <- ZTestLogger.logOutput
        line = logs.find(_.message() == "Access token issued to a workload")
      } yield assertTrue(
        line.flatMap(_.annotations.get("workload")) == Some("agent/1?level=ERROR"),
        line.flatMap(_.annotations.get("provider")) == Some("https://acme.agents.platform.example"),
        line.flatMap(_.annotations.get("tenant")) == Some("acme")
      )
    },
    test("a workload that can't be read doesn't stop the response: the token is issued by then") {
      run(nothing)(action("JWT_BEARER", ""","wagUsed":true""")).map(r => assertTrue(r.status == 200))
    }
  )

  private val actions = suite("other actions")(
    test("INVALID_CLIENT is 401 with a challenge") {
      run(nothing)(action("INVALID_CLIENT")).map { r =>
        assertTrue(
          r.status == 401,
          r.body == "content",
          r.headers.get("WWW-Authenticate") == Some("Basic realm=\"token\"")
        )
      }
    },
    test("BAD_REQUEST is 400, INTERNAL_SERVER_ERROR 500, OK and ID_TOKEN_REISSUABLE 200") {
      ZIO
        .foreach(List("BAD_REQUEST", "INTERNAL_SERVER_ERROR", "OK", "ID_TOKEN_REISSUABLE"))(a =>
          run(nothing)(action(a))
        )
        .map(rs => assertTrue(rs.map(_.status) == List(400, 500, 200, 200), rs.forall(_.body == "content")))
    },
    test("TOKEN_EXCHANGE and NATIVE_SSO go to the application, and are refused if it doesn't support them") {
      for {
        exchange <- run(everything)(action("TOKEN_EXCHANGE"))
        sso      <- run(everything)(action("NATIVE_SSO"))
        no1      <- run(nothing)(action("TOKEN_EXCHANGE"))
        no2      <- run(nothing)(action("NATIVE_SSO"))
      } yield assertTrue(
        exchange.body == "exchange",
        sso.body == "sso",
        no1.status == 400,
        no1.body.contains("unsupported_grant_type"),
        no2.status == 400,
        no2.body.contains("invalid_grant")
      )
    },
    test("PASSWORD with the right password issues a token for the user") {
      run(everything)(
        action("PASSWORD", ""","username":"ann","password":"right","ticket":"t-1""""),
        AuthleteApi.TokenIssue -> """{"action":"OK","responseContent":"issued"}"""
      ).flatMap { r =>
        r.client.requests.map(_.collectFirst { case (request = i: TokenIssueRequest) => i }).map { issue =>
          assertTrue(
            r.status == 200,
            r.body == "issued",
            issue.map(_.getTicket) == Some("t-1"),
            issue.map(_.getSubject) == Some("user-1"),
            issue.map(_.getProperties.toList.map(_.getKey)) == Some(List("plan"))
          )
        }
      }
    },
    test("PASSWORD with a wrong password is failed, and no token is issued") {
      run(everything)(
        action("PASSWORD", ""","username":"ann","password":"wrong","ticket":"t-1""""),
        AuthleteApi.TokenFail -> """{"action":"BAD_REQUEST","responseContent":"failed"}"""
      ).flatMap { r =>
        r.client.requests.map { rs =>
          val reason = rs.collectFirst { case (request = f: TokenFailRequest) => f.getReason.name }
          assertTrue(
            r.status == 400,
            r.body == "failed",
            reason == Some("INVALID_RESOURCE_OWNER_CREDENTIALS"),
            rs.map(_.api) == List(AuthleteApi.Token, AuthleteApi.TokenFail)
          )
        }
      }
    },
    test("the nonce and the challenge from Authlete become headers") {
      run(nothing)(action("OK", ""","dpopNonce":"n-1","attestationChallenge":"c-1"""")).map { r =>
        assertTrue(
          r.headers.get("DPoP-Nonce") == Some("n-1"),
          r.headers.get("OAuth-Client-Attestation-Challenge") == Some("c-1")
        )
      }
    }
  )

  private val request = suite("the request to Authlete")(
    test("has the form, the client credentials, the certificates, the proofs and the options") {
      val basic  = "Basic " + Base64.getEncoder.encodeToString("client-1:s3cret".getBytes)
      val params = TokenRequestParams(
        form,
        authorization = Some(basic),
        clientCertificatePath = List("own", "intermediate", "root"),
        dpop = Some("proof"),
        clientAttestation = Some("attestation"),
        clientAttestationPop = Some("pop")
      )
      val traced = RequestOptions(Map("X-Trace" -> "1"))
      run(everything, params, TokenRequestOptions(token = traced))(action("OK")).flatMap(_.client.requests).map { rs =>
        val sent = rs.collect { case (request = t: TokenRequest) => t }
        assertTrue(
          sent.map(_.getParameters) == List(form),
          sent.map(_.getClientId) == List("client-1"),
          sent.map(_.getClientSecret) == List("s3cret"),
          sent.map(_.getClientCertificate) == List("own"),
          sent.flatMap(_.getClientCertificatePath.toList) == List("intermediate", "root"),
          sent.map(_.getDpop) == List("proof"),
          sent.map(_.getHtm) == List("POST"),
          sent.map(_.getOauthClientAttestation) == List("attestation"),
          sent.map(_.getOauthClientAttestationPop) == List("pop"),
          sent.flatMap(_.getProperties.toList.map(_.getValue)) == List("gold"),
          rs.map(_.options) == List(traced)
        )
      }
    },
    test("its parameters don't show the credentials when printed") {
      assertTrue(!TokenRequestParams(form, authorization = Some("Basic abc")).toString.contains("abc"))
    }
  )

  private val failures = suite("failures")(
    test("overload skips Authlete and interruption restores capacity") {
      (for {
        client  <- ZIO.service[StubAuthleteClient]
        entered <- zio.Promise.make[Nothing, Unit]
        resume  <- zio.Promise.make[Nothing, Unit]
        spi = new TokenRequestHandlerSpi {
          override def properties: UIO[List[Property]] = entered.succeed(()) *> resume.await.as(Nil)
        }
        handler <- TokenRequestHandler.make(client, spi, wag.model.TokenRequestLimit(1))
        request = handler.handle(TokenRequestParams(form))
        first    <- request.fork
        _        <- entered.await
        busy     <- request
        body     <- busy.body.asString
        before   <- client.requests
        exit     <- first.interrupt
        _        <- resume.succeed(())
        accepted <- request
      } yield assertTrue(
        exit.causeOption.exists(_.isInterruptedOnly),
        busy.status.code == 503,
        busy.headers.get("Retry-After").contains("1"),
        body.contains("temporarily_unavailable"),
        before.isEmpty,
        accepted.status.code == 200
      ))
        .provide(StubAuthleteClient.layer(AuthleteApi.Token -> StubAuthleteClient.WagAccepted))
    },
    test("a failed call is a fixed 500, with the reason only in the log") {
      for {
        r    <- run(nothing)()
        logs <- ZTestLogger.logOutput
      } yield assertTrue(
        r.status == 500,
        r.body.contains("server_error"),
        !r.body.contains("secret internal detail"),
        logs.exists(_.annotations.get("reason") == Some("secret internal detail"))
      )
    },
    test("an action this version doesn't know is a 500") {
      ZIO
        .foreach(List("""{"action":"BRAND_NEW","responseContent":"x"}""", "{}"))(a =>
          run(nothing)(AuthleteApi.Token -> a)
        )
        .map(rs => assertTrue(rs.map(_.status) == List(500, 500), rs.forall(_.body.contains("server_error"))))
    },
    test("an Authlete failure cannot hide a defect in a finalizer") {
      val failing = new TokenRequestHandlerSpi {
        override def jwtBearer(r: TokenResponse, h: Headers): IO[AuthleteError, Option[Response]] =
          ZIO.fail(AuthleteError.UnknownAction(AuthleteApi.Token)).ensuring(ZIO.dieMessage("cleanup failed"))
      }
      for {
        result <- run(failing)(action("JWT_BEARER"))
        logs   <- ZTestLogger.logOutput
      } yield assertTrue(
        result.status == 500,
        !result.body.contains("cleanup failed"),
        logs.count(_.cause.isDie) == 1
      )
    },
    test("a crash in the application's code is a fixed 500") {
      val crashing = new TokenRequestHandlerSpi {
        override def jwtBearer(r: TokenResponse, h: Headers): IO[AuthleteError, Option[Response]] =
          ZIO.die(RuntimeException("secret crash"))
      }
      for {
        r     <- run(crashing)(action("JWT_BEARER"))
        lines <- ZTestLogger.logOutput
        causes = lines.map(_.cause).filter(_.isDie)
      } yield assertTrue(
        r.status == 500,
        !r.body.contains("secret"),
        // Logged once, with the trace of the fiber that crashed.
        causes.sizeIs == 1,
        causes.forall(_.traces.exists(!_.isEmpty))
      )
    }
  )

  def spec: Spec[Any, Any] =
    suite("TokenRequestHandler")(wagGrant, actions, request, failures) @@ TestAspect.sequential
}
