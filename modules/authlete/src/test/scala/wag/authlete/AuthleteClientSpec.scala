package wag.authlete

import com.authlete.common.dto.{BackchannelLogoutTokenRequest, TokenRequest}
import com.nimbusds.jose.util.JSONObjectUtils
import zio.http.{Client, Request, Response, Status, TestClient}
import zio.test.{Spec, TestClock, ZIOSpecDefault, assertTrue}
import zio.{Config, ConfigProvider, IO, Ref, UIO, ZIO, ZLayer, durationInt}

import wag.authlete.model.{ServiceId, WagServiceConfig, WorkloadIdentityProvider}
import wag.model.{ClaimName, HttpsUrl, IssuerId}

object AuthleteClientSpec extends ZIOSpecDefault {

  private val config =
    AuthleteConfig(HttpsUrl("https://us.authlete.com/"), ServiceId(42L), Config.Secret("service-token"))

  /** What `call` gives, and the requests it sent, when the server answers like this. */
  private def calling[A](answer: Request => UIO[Response])(
      call: AuthleteClient => ZIO[Any, AuthleteError, A]
  ): ZIO[TestClient & Client, Nothing, (Either[AuthleteError, A], List[Request])] =
    for {
      seen   <- Ref.make(List.empty[Request])
      _      <- ZIO.serviceWithZIO[TestClient](_.setFallbackHandler(r => seen.update(r :: _) *> answer(r)))
      result <- ZIO
        .serviceWithZIO[AuthleteClient](call)
        .either
        .provideSome[Client](AuthleteClient.http, ZLayer.succeed(config))
      sent <- seen.get
    } yield (result, sent.reverse)

  private def json(body: String): Request => UIO[Response] = _ => ZIO.succeed(Response.json(body))

  def spec: Spec[Any, Any] = suite("AuthleteClient")(
    test("a WAG token request: path, bearer token, JSON body, and the workload in the answer") {
      for {
        (result, sent) <- calling(json(StubAuthleteClient.WagAccepted))(_.token(TokenRequest().setParameters("a=b")))
        body           <- ZIO.foreach(sent)(_.body.asString)
      } yield assertTrue(
        sent.map(_.url.encode) == List("/api/42/auth/token"),
        sent.map(_.headers.get("Authorization")) == List(Some("Bearer service-token")),
        sent.map(_.headers.get("Content-Type")) == List(Some("application/json")),
        body.map(b => JSONObjectUtils.getString(JSONObjectUtils.parse(b), "parameters")) == List("a=b"),
        result.map(_.getWorkload.getIdentifier) == Right("agent/7f3d9as3")
      )
    },
    test("backchannelLogoutToken") {
      val request =
        BackchannelLogoutTokenRequest().setClientIdentifier("client-1").setSubject("user-1").setSessionId("s-1")
      val answer = """{"action":"OK","logoutToken":"jwt","backchannelLogoutUri":"https://client.example/logout"}"""
      for {
        (result, sent) <- calling(json(answer))(_.backchannelLogoutToken(request))
        body           <- ZIO.foreach(sent)(_.body.asString.map(JSONObjectUtils.parse))
      } yield assertTrue(
        sent.map(_.url.encode) == List("/api/42/backchannel/logout/token"),
        body.map(JSONObjectUtils.getString(_, "clientIdentifier")) == List("client-1"),
        body.map(JSONObjectUtils.getString(_, "subject")) == List("user-1"),
        body.map(JSONObjectUtils.getString(_, "sessionId")) == List("s-1"),
        result.map(_.getAction.name) == Right("OK"),
        result.map(_.getLogoutToken) == Right("jwt"),
        result.map(_.getBackchannelLogoutUri.toString) == Right("https://client.example/logout")
      )
    },
    test("the WAG settings of a service are read, changed and written back, and the others kept") {
      val settings = WagServiceConfig(
        supported = true,
        List(WorkloadIdentityProvider(IssuerId("https://acme.agents.platform.example"), Some(ClaimName("tenant"))))
      )
      for {
        (result, sent) <- calling(json("""{"serviceName":"tickets"}""")) { client =>
          client.getService().flatMap(service => client.updateService(settings.applyTo(service)))
        }
        body <- ZIO.foreach(sent.lastOption)(_.body.asString.map(JSONObjectUtils.parse))
      } yield assertTrue(
        result.isRight,
        sent.map(_.method.name) == List("GET", "POST"),
        sent.map(_.url.path.encode) == List("/api/42/service/get", "/api/42/service/update"),
        body.map(JSONObjectUtils.getString(_, "serviceName")) == Some("tickets"),
        body.map(JSONObjectUtils.getBoolean(_, "wagSupported")) == Some(true)
      )
    },
    test("custom headers are sent, but can't replace the reserved ones") {
      val options = RequestOptions(Map("X-Trace" -> "1", "authorization" -> "Bearer other"))
      calling(json("{}"))(_.token(TokenRequest(), options)).map { (_, sent) =>
        assertTrue(
          sent.map(_.headers.get("X-Trace")) == List(Some("1")),
          sent.map(_.headers.toList.filter(_.headerName.equalsIgnoreCase("authorization")).map(_.renderedValue)) ==
            List(List("Bearer service-token"))
        )
      }
    },
    test("another status, and an answer that isn't JSON or is empty, are errors that don't quote the answer") {
      for {
        (status, _) <- calling(_ => ZIO.succeed(Response.text("secret").status(Status.Unauthorized)))(
          _.token(TokenRequest())
        )
        (text, _)  <- calling(json("secret"))(_.token(TokenRequest()))
        (empty, _) <- calling(json(""))(_.token(TokenRequest()))
      } yield assertTrue(
        status == Left(
          AuthleteError.CallFailed(AuthleteApi.Token, "POST https://us.authlete.com/api/42/auth/token returned 401")
        ),
        text.left.exists(e => e.api == AuthleteApi.Token && !e.reason.contains("secret")),
        empty == Left(AuthleteError.UnreadableResponse(AuthleteApi.Token, "empty body"))
      )
    },
    test("a server that doesn't answer times out") {
      for {
        fiber       <- calling(_ => ZIO.never)(_.token(TokenRequest())).fork
        _           <- TestClock.adjust(10.seconds)
        (result, _) <- fiber.join
      } yield assertTrue(result.left.exists(_.reason.contains("timed out")))
    },
    test("the settings are read from the configuration, checked, and don't print the token") {
      def load(id: String): IO[Config.Error, AuthleteConfig] =
        ZIO
          .service[AuthleteConfig]
          .provide(AuthleteConfig.layer)
          .withConfigProvider(
            ConfigProvider.fromMap(
              Map(
                "authlete.base-url"     -> "https://us.authlete.com",
                "authlete.service-id"   -> id,
                "authlete.access-token" -> "service-token"
              )
            )
          )
      for {
        good <- load("42")
        bad  <- load("-1").either
      } yield assertTrue(
        good.serviceId == ServiceId(42L),
        good.accessToken.stringValue == "service-token",
        !good.toString.contains("service-token"),
        bad.left.exists(_.toString.contains("authlete.service-id: Should be strictly positive"))
      )
    }
  ).provide(TestClient.layer)
}
