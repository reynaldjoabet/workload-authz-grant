package wag.authlete

import com.authlete.common.dto.*
import com.authlete.common.util.Utils
import zio.http.{Client, Header, Headers}
import zio.{IO, URLayer, ZIO, ZLayer}

import wag.model.HttpsUrl
import wag.server.http.CommonHttpClient

/** The Authlete APIs that a token endpoint with Workload Authorization Grant needs. */
trait AuthleteClient {

  /** Call `/api/{serviceId}/auth/token` API. */
  def token(
      request: TokenRequest,
      options: RequestOptions = RequestOptions.Empty
  ): IO[AuthleteError, TokenResponse]

  /** Call `/api/{serviceId}/auth/token/issue` API. */
  def tokenIssue(
      request: TokenIssueRequest,
      options: RequestOptions = RequestOptions.Empty
  ): IO[AuthleteError, TokenIssueResponse]

  /** Call `/api/{serviceId}/auth/token/fail` API. */
  def tokenFail(
      request: TokenFailRequest,
      options: RequestOptions = RequestOptions.Empty
  ): IO[AuthleteError, TokenFailResponse]

  /** Call `/api/{serviceId}/auth/token/create` API. */
  def tokenCreate(
      request: TokenCreateRequest,
      options: RequestOptions = RequestOptions.Empty
  ): IO[AuthleteError, TokenCreateResponse]

  /** Call `/api/{serviceId}/auth/introspection` API. */
  def introspection(
      request: IntrospectionRequest,
      options: RequestOptions = RequestOptions.Empty
  ): IO[AuthleteError, IntrospectionResponse]

  /** Call `/api/{serviceId}/service/get` API. */
  def getService(options: RequestOptions = RequestOptions.Empty): IO[AuthleteError, Service]

  /** Call `/api/{serviceId}/service/update` API. It replaces the whole service: change what [[getService]] gives, e.g.
    * with [[wag.authlete.model.WagServiceConfig.applyTo]].
    */
  def updateService(service: Service, options: RequestOptions = RequestOptions.Empty): IO[AuthleteError, Service]

  /** Call Authlete's `/backchannel/logout/token` API.
    *
    * @param request
    *   Request parameters passed to the API.
    * @param options
    *   Request options.
    * @return
    *   Response from the API.
    */
  def backchannelLogoutToken(
      request: BackchannelLogoutTokenRequest,
      options: RequestOptions = RequestOptions.Empty
  ): IO[AuthleteError, BackchannelLogoutTokenResponse]
}

object AuthleteClient {

  /** '''Do not provide `Client.default`:''' it accepts any TLS certificate, so anyone on the network path could read
    * the service's access token and answer in Authlete's place. Use a client that checks them, as in the README.
    */
  val http: URLayer[Client & AuthleteConfig, AuthleteClient] = ZLayer {
    for {
      client <- ZIO.service[Client]
      config <- ZIO.service[AuthleteConfig]
    } yield HttpAuthleteClient(CommonHttpClient(client), config)
  }
}

private final class HttpAuthleteClient(http: CommonHttpClient, config: AuthleteConfig) extends AuthleteClient {

  def token(request: TokenRequest, options: RequestOptions): IO[AuthleteError, TokenResponse] =
    post(AuthleteApi.Token, request, classOf[TokenResponse], options)

  def tokenIssue(request: TokenIssueRequest, options: RequestOptions): IO[AuthleteError, TokenIssueResponse] =
    post(AuthleteApi.TokenIssue, request, classOf[TokenIssueResponse], options)

  def tokenFail(request: TokenFailRequest, options: RequestOptions): IO[AuthleteError, TokenFailResponse] =
    post(AuthleteApi.TokenFail, request, classOf[TokenFailResponse], options)

  def tokenCreate(request: TokenCreateRequest, options: RequestOptions): IO[AuthleteError, TokenCreateResponse] =
    post(AuthleteApi.TokenCreate, request, classOf[TokenCreateResponse], options)

  def introspection(request: IntrospectionRequest, options: RequestOptions): IO[AuthleteError, IntrospectionResponse] =
    post(AuthleteApi.Introspection, request, classOf[IntrospectionResponse], options)

  def getService(options: RequestOptions): IO[AuthleteError, Service] =
    http
      .getJson(url(AuthleteApi.ServiceGet), config.maxBodyBytes, config.timeout, headers(options))
      .mapError(AuthleteError.CallFailed(AuthleteApi.ServiceGet, _))
      .flatMap(read(AuthleteApi.ServiceGet, _, classOf[Service]))

  def updateService(service: Service, options: RequestOptions): IO[AuthleteError, Service] =
    post(AuthleteApi.ServiceUpdate, service, classOf[Service], options)

  def backchannelLogoutToken(
      request: BackchannelLogoutTokenRequest,
      options: RequestOptions
  ): IO[AuthleteError, BackchannelLogoutTokenResponse] =
    post(AuthleteApi.BackchannelLogoutToken, request, classOf[BackchannelLogoutTokenResponse], options)

  private def post[A](api: AuthleteApi, request: Object, responseClass: Class[A], options: RequestOptions) =
    http
      .postJson(url(api), Utils.toJson(request), config.maxBodyBytes, config.timeout, headers(options))
      .mapError(AuthleteError.CallFailed(api, _))
      .flatMap(read(api, _, responseClass))

  private def read[A](api: AuthleteApi, body: String, responseClass: Class[A]): IO[AuthleteError, A] =
    ZIO
      .attempt(Option(Utils.fromJson(body, responseClass)))
      // Not the parser's message, which can quote the body: that may hold a token.
      .mapError(e => AuthleteError.UnreadableResponse(api, e.getClass.getSimpleName))
      .someOrFail(AuthleteError.UnreadableResponse(api, "empty body"))

  // The base URL is an https URL, and a path is added to it, so it stays one.
  private def url(api: AuthleteApi): HttpsUrl =
    HttpsUrl.assume(s"${config.baseUrl.stripSuffix("/")}/api/${config.serviceId}${api.path}")

  private def headers(options: RequestOptions): Headers =
    Headers.fromIterable(options.allowedHeaders.map((name, value) => Header.Custom(name, value))) ++
      Headers(Header.Authorization.Bearer(config.accessToken))
}
