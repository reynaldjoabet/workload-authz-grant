package wag.authlete

import com.authlete.common.dto.*
import com.authlete.common.util.Utils
import zio.{IO, Ref, UIO, ULayer, ZIO, ZLayer}

/** Answers with fixed JSON, as an Authlete server would, and keeps what it was asked. An API without an answer fails.
  */
final class StubAuthleteClient(answers: Map[AuthleteApi, String], asked: Ref[List[StubAuthleteClient.Asked]])
    extends AuthleteClient {

  def requests: UIO[List[StubAuthleteClient.Asked]] = asked.get.map(_.reverse)

  private def call[A](
      api: AuthleteApi,
      request: Object,
      answer: Class[A],
      options: RequestOptions
  ): IO[AuthleteError, A] =
    asked.update((api = api, request = request, options = options) :: _) *>
      ZIO
        .fromOption(answers.get(api))
        .mapBoth(_ => AuthleteError.CallFailed(api, "secret internal detail"), Utils.fromJson(_, answer))

  def token(r: TokenRequest, o: RequestOptions): IO[AuthleteError, TokenResponse] =
    call(AuthleteApi.Token, r, classOf[TokenResponse], o)
  def tokenIssue(r: TokenIssueRequest, o: RequestOptions): IO[AuthleteError, TokenIssueResponse] =
    call(AuthleteApi.TokenIssue, r, classOf[TokenIssueResponse], o)
  def tokenFail(r: TokenFailRequest, o: RequestOptions): IO[AuthleteError, TokenFailResponse] =
    call(AuthleteApi.TokenFail, r, classOf[TokenFailResponse], o)
  def tokenCreate(r: TokenCreateRequest, o: RequestOptions): IO[AuthleteError, TokenCreateResponse] =
    call(AuthleteApi.TokenCreate, r, classOf[TokenCreateResponse], o)
  def introspection(r: IntrospectionRequest, o: RequestOptions): IO[AuthleteError, IntrospectionResponse] =
    call(AuthleteApi.Introspection, r, classOf[IntrospectionResponse], o)
  def getService(o: RequestOptions): IO[AuthleteError, Service] = call(AuthleteApi.ServiceGet, "", classOf[Service], o)
  def updateService(s: Service, o: RequestOptions): IO[AuthleteError, Service] =
    call(AuthleteApi.ServiceUpdate, s, classOf[Service], o)
  def backchannelLogoutToken(
      r: BackchannelLogoutTokenRequest,
      o: RequestOptions
  ): IO[AuthleteError, BackchannelLogoutTokenResponse] =
    call(AuthleteApi.BackchannelLogoutToken, r, classOf[BackchannelLogoutTokenResponse], o)
}

object StubAuthleteClient {
  type Asked = (api: AuthleteApi, request: Object, options: RequestOptions)

  def layer(answers: (AuthleteApi, String)*): ULayer[StubAuthleteClient] =
    ZLayer(Ref.make(List.empty[Asked]).map(StubAuthleteClient(answers.toMap, _)))

  /** What `/auth/token` answers when a WAG was accepted. */
  val WagAccepted: String =
    """{
      |  "resultCode": "A050001",
      |  "action": "JWT_BEARER",
      |  "wagUsed": true,
      |  "responseContent": "{\"access_token\":\"at-1\",\"token_type\":\"Bearer\"}",
      |  "workload": {
      |    "provider": "https://acme.agents.platform.example",
      |    "tenant": "acme",
      |    "identifier": "agent/7f3d9as3",
      |    "nickname": "Database Migration helper"
      |  }
      |}""".stripMargin
}
