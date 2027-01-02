package wag.authlete.token

import com.authlete.common.dto.TokenFailRequest.Reason
import com.authlete.common.dto.{ApiResponse, TokenRequest, TokenResponse}
import com.authlete.common.dto.{TokenFailRequest, TokenFailResponse, TokenIssueRequest, TokenIssueResponse}
import zio.http.{Body, Header, Headers, Response, Status}
import zio.{IO, Semaphore, UIO, URLayer, ZIO, ZLayer}

import wag.authlete.model.WagTokenResponse
import wag.authlete.{AuthleteApi, AuthleteClient, AuthleteError}
import wag.model.TokenRequestLimit
import wag.server.token.OAuthError
import wag.server.http.{AuthorizationServerRoutes, LogContext, TokenEndpointHeaders}

/** Handler for token requests to a token endpoint of OAuth 2.0 (RFC 6749 section 3.2).
  *
  * [[handle]] calls Authlete's `/auth/token` API, receives a response from the API, and dispatches processing according
  * to the `action` parameter in the response. Use what it returns as the response from the endpoint to the client
  * application.
  */
final class TokenRequestHandler private (client: AuthleteClient, spi: TokenRequestHandlerSpi, places: Semaphore) {
  import TokenRequestHandler.{*, given}

  /** Handle a token request.
    *
    * It always gives a response. A failed call to Authlete, or a defect, is logged and answered with a fixed 500: the
    * cause can hold internal details, so the client application does not see it.
    *
    * @param params
    *   Parameters needed to handle the token request.
    * @param options
    *   The request options for the Authlete APIs.
    * @return
    *   A response that should be returned from the endpoint to the client application.
    */
  def handle(params: TokenRequestParams, options: TokenRequestOptions = TokenRequestOptions()): UIO[Response] =
    places
      .tryWithPermit(ZIO.suspendSucceed(process(params, options)))
      .map(_.getOrElse(Busy))
      .catchAllCause { cause =>
        // Recovering a typed failure first would discard defects from failing finalizers.
        if (cause.isDie) ZIO.logErrorCause("Unexpected error in TokenRequestHandler", cause).as(ServerError)
        else
          cause.failureOption match {
            case Some(e) =>
              (ZIO.logError("Token request failed: no usable answer from Authlete") @@
                LogContext.kv("api" -> e.api.path, "reason" -> e.reason)).as(ServerError)
            case None => ZIO.refailCause(cause.stripFailures)
          }
      }

  /** Process the parameters of the token request. */
  private def process(params: TokenRequestParams, options: TokenRequestOptions): IO[AuthleteError, Response] =
    for {
      request  <- tokenRequest(params)
      response <- client.token(request, options.token)
      // 'action' in the response denotes the next action which this service implementation should take.
      action <- ZIO.fromOption(Option(response.getAction)).orElseFail(AuthleteError.UnknownAction(AuthleteApi.Token))
      // Additional HTTP headers.
      headers = additionalHeaders(response)
      result <- dispatch(action, response, headers, options)
    } yield result

  private def tokenRequest(params: TokenRequestParams): UIO[TokenRequest] =
    // Extra properties to associate with an access token.
    spi.properties.map { properties =>
      val credentials = params.clientCredentials
      TokenRequest()
        .setParameters(params.parameters)
        .setClientId(credentials.id.orNull)
        .setClientSecret(credentials.secret.orNull)
        .setProperties(properties.toArray)
        // The first one in the certificate path is the client's certificate.
        .setClientCertificate(params.clientCertificatePath.headOption.orNull)
        // The second and subsequent elements in the client certificate path.
        .setClientCertificatePath(params.clientCertificatePath.drop(1).toArray)
        .setDpop(params.dpop.orNull)
        .setHtm(params.htm)
        .setHtu(params.htu.orNull)
        .setOauthClientAttestation(params.clientAttestation.orNull)
        .setOauthClientAttestationPop(params.clientAttestationPop.orNull)
    }

  /** Dispatch according to the action. */
  private def dispatch(
      action: TokenResponse.Action,
      response: TokenResponse,
      headers: Headers,
      options: TokenRequestOptions
  ): IO[AuthleteError, Response] = {
    // The content of the response to the client application.
    val content = response.getResponseContent
    action match {
      case TokenResponse.Action.INVALID_CLIENT =>
        // 401 Unauthorized
        logRefusal(response).as(json(Status.Unauthorized, content, headers ++ Challenge))

      case TokenResponse.Action.INTERNAL_SERVER_ERROR =>
        // 500 Internal Server Error
        logServerError(AuthleteApi.Token, response).as(json(Status.InternalServerError, content, headers))

      case TokenResponse.Action.BAD_REQUEST =>
        // 400 Bad Request
        logRefusal(response).as(json(Status.BadRequest, content, headers))

      case TokenResponse.Action.PASSWORD =>
        // Process the token request whose flow is "Resource Owner Password Credentials".
        handlePassword(response, headers, options)

      case TokenResponse.Action.OK =>
        // 200 OK
        ZIO.succeed(json(Status.Ok, content, headers))

      case TokenResponse.Action.TOKEN_EXCHANGE =>
        // Process the token exchange request (RFC 8693)
        spi.tokenExchange(response, headers).map(_.getOrElse(UnsupportedGrantType))

      case TokenResponse.Action.JWT_BEARER =>
        WagTokenResponse.from(response) match {
          // Workload Authorization Grant (WAG)
          case Some(wag) =>
            // 200 OK
            logWorkload(wag).as(json(Status.Ok, content, headers))

          // Process the token request which uses the grant type
          // urn:ietf:params:oauth:grant-type:jwt-bearer (RFC 7523).
          case None => spi.jwtBearer(response, headers).map(_.getOrElse(UnsupportedGrantType))
        }

      case TokenResponse.Action.ID_TOKEN_REISSUABLE =>
        // The flow of the token request is the refresh token flow and an ID token can be reissued.
        //
        // Note that answering 200 OK here will result in that the token endpoint behaves in the same way as before and
        // no ID token is reissued.
        ZIO.succeed(json(Status.Ok, content, headers))

      case TokenResponse.Action.NATIVE_SSO =>
        // The token request complies with the "OpenID Connect Native SSO for Mobile Apps 1.0" specification
        // (a.k.a. "Native SSO").
        spi.nativeSso(response, headers).map(_.getOrElse(NativeSsoNotSupported))
    }
  }

  /** Process the token request whose flow is "Resource Owner Password Credentials". */
  private def handlePassword(
      response: TokenResponse,
      headers: Headers,
      options: TokenRequestOptions
  ): IO[AuthleteError, Response] = {
    // The ticket for Authlete's /auth/token/* API.
    val ticket = response.getTicket
    // Validate the credentials.
    spi.authenticateUser(response.getUsername, response.getPassword).flatMap {
      case Some(subject) =>
        // Issue an access token and optionally an ID token.
        spi.properties.flatMap { properties =>
          val request = TokenIssueRequest().setTicket(ticket).setSubject(subject).setProperties(properties.toArray)
          client.tokenIssue(request, options.tokenIssue).flatMap(issued(_, headers))
        }
      case None =>
        // The credentials are invalid. An access token is not issued.
        val request = TokenFailRequest().setTicket(ticket).setReason(Reason.INVALID_RESOURCE_OWNER_CREDENTIALS)
        client.tokenFail(request, options.tokenFail).flatMap(failed(_, headers))
    }
  }

  private def issued(response: TokenIssueResponse, headers: Headers): IO[AuthleteError, Response] =
    Option(response.getAction) match {
      case Some(TokenIssueResponse.Action.OK) =>
        // 200 OK
        ZIO.succeed(json(Status.Ok, response.getResponseContent, headers))
      case Some(TokenIssueResponse.Action.INTERNAL_SERVER_ERROR) =>
        // 500 Internal Server Error
        logServerError(AuthleteApi.TokenIssue, response)
          .as(json(Status.InternalServerError, response.getResponseContent, headers))
      case None => ZIO.fail(AuthleteError.UnknownAction(AuthleteApi.TokenIssue))
    }

  private def failed(response: TokenFailResponse, headers: Headers): IO[AuthleteError, Response] =
    Option(response.getAction) match {
      case Some(TokenFailResponse.Action.BAD_REQUEST) =>
        // 400 Bad Request
        logRefusal(response).as(json(Status.BadRequest, response.getResponseContent, headers))
      case Some(TokenFailResponse.Action.INTERNAL_SERVER_ERROR) =>
        // 500 Internal Server Error
        logServerError(AuthleteApi.TokenFail, response)
          .as(json(Status.InternalServerError, response.getResponseContent, headers))
      case None => ZIO.fail(AuthleteError.UnknownAction(AuthleteApi.TokenFail))
    }
}

object TokenRequestHandler {

  // Java enums have no CanEqual, which matching on their values needs.
  // One given for every java.lang.Enum would do, but -Wunused then reports it as unused (Scala 3.9.0).
  private given tokenAction: CanEqual[TokenResponse.Action, TokenResponse.Action]           = CanEqual.derived
  private given issueAction: CanEqual[TokenIssueResponse.Action, TokenIssueResponse.Action] = CanEqual.derived
  private given failAction: CanEqual[TokenFailResponse.Action, TokenFailResponse.Action]    = CanEqual.derived

  private val DefaultLimit = TokenRequestLimit(256)
  private val Busy         = AuthorizationServerRoutes.error(OAuthError.serverBusy)

  /** Share one handler across requests. Authlete validates the grant, so admission precedes the first API call. */
  def make(
      client: AuthleteClient,
      spi: TokenRequestHandlerSpi,
      maxTokenRequests: TokenRequestLimit = DefaultLimit
  ): UIO[TokenRequestHandler] =
    Semaphore.make(maxTokenRequests.toLong).map(new TokenRequestHandler(client, spi, _))

  def limited(
      maxTokenRequests: TokenRequestLimit
  ): URLayer[AuthleteClient & TokenRequestHandlerSpi, TokenRequestHandler] =
    ZLayer.fromZIO(
      ZIO.fromFunctionZIO((client: AuthleteClient, spi: TokenRequestHandlerSpi) => make(client, spi, maxTokenRequests))
    )

  val layer: URLayer[AuthleteClient & TokenRequestHandlerSpi, TokenRequestHandler] = limited(DefaultLimit)

  /** The value for `WWW-Authenticate` header on 401 Unauthorized. */
  private val Challenge = Headers("WWW-Authenticate", "Basic realm=\"token\"")

  // A token response that indicates that the grant type is not supported.
  private val UnsupportedGrantType = json(Status.BadRequest, """{"error":"unsupported_grant_type"}""")

  private val NativeSsoNotSupported = json(
    Status.BadRequest,
    """{"error":"invalid_grant","error_description":"The token request appears to comply with the Native SSO """ +
      """specification, but this authorization server has not implemented support for it yet."}"""
  )

  private val ServerError = json(
    Status.InternalServerError,
    """{"error":"server_error","error_description":"The authorization server could not process the request"}"""
  )

  private def additionalHeaders(response: TokenResponse): Headers =
    Headers.fromIterable(
      Option(response.getDpopNonce).map(Header.Custom("DPoP-Nonce", _)) ++
        Option(response.getAttestationChallenge).map(Header.Custom("OAuth-Client-Attestation-Challenge", _))
    )

  private def json(status: Status, content: String, headers: Headers = Headers.empty): Response = {
    val fixed = ("Content-Type" -> "application/json;charset=UTF-8") :: TokenEndpointHeaders.NoStore
    Response(
      status,
      Headers.fromIterable(fixed.map((name, value) => Header.Custom(name, value))) ++ headers,
      Body.fromString(Option(content).getOrElse(""))
    )
  }

  private def logRefusal(response: ApiResponse): UIO[Unit] =
    ZIO.logInfo("Authlete refused a token request") @@ resultCode(response)

  private def logServerError(api: AuthleteApi, response: ApiResponse): UIO[Unit] =
    ZIO.logError("Authlete reported a server error for a token request") @@ LogContext.kv("api" -> api.path) @@
      resultCode(response)

  // Not the result message, which can quote the request.
  private def resultCode(response: ApiResponse) =
    LogContext.kv("resultCode" -> Option(response.getResultCode).getOrElse("none"))

  /** The access token is issued by now, so a workload that cannot be read is only logged. */
  private def logWorkload(wag: Either[String, WagTokenResponse]): UIO[Unit] = wag match {
    case Right(WagTokenResponse(workload)) =>
      ZIO.logInfo("Access token issued to a workload") @@ LogContext.kv(
        "provider" -> loggable(workload.provider),
        "tenant"   -> workload.tenant.fold("none")(loggable),
        "workload" -> loggable(workload.identifier)
      )
    case Left(reason) =>
      ZIO.logWarning("Access token issued to a workload that Authlete did not describe properly") @@
        LogContext.kv("reason" -> loggable(reason))
  }

  /** The platform chose these values: printable ASCII only, so they can't start a log line of their own, and not long.
    */
  private def loggable(value: String): String =
    value.take(256).map(c => if (c > ' ' && c <= '~') c else '?')
}
