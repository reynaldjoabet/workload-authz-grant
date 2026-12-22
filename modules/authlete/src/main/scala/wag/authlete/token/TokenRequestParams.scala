package wag.authlete.token

import com.authlete.common.web.BasicCredentials

import wag.authlete.RequestOptions

/** Parameters passed to [[TokenRequestHandler.handle]].
  *
  * Not a case class, because it holds credentials: printing it shows none of them.
  *
  * @param parameters
  *   The request parameters of the token request, form-encoded.
  * @param authorization
  *   The value of the `Authorization` header in the token request. A pair of client ID and client secret is embedded
  *   there when the client authentication method is `client_secret_basic`.
  * @param clientCertificatePath
  *   The path of the client's certificate, each in PEM format. The first item in the list is the client's certificate
  *   itself (RFC 8705).
  * @param dpop
  *   The DPoP proof JWT (the value of the `DPoP` HTTP header).
  * @param htm
  *   The HTTP method of the token request. The value should be `POST` unless new specifications allowing other HTTP
  *   methods at the token endpoint are developed. It is used to validate the DPoP proof JWT.
  * @param htu
  *   The URL of the token endpoint. If this parameter is omitted, the `tokenEndpoint` property of the service will be
  *   used as the default value. It is used to validate the DPoP proof JWT.
  * @param clientAttestation
  *   The value of the `OAuth-Client-Attestation` HTTP header (OAuth 2.0 Attestation-Based Client Authentication).
  * @param clientAttestationPop
  *   The value of the `OAuth-Client-Attestation-PoP` HTTP header.
  */
final class TokenRequestParams(
    val parameters: String,
    val authorization: Option[String] = None,
    val clientCertificatePath: List[String] = Nil,
    val dpop: Option[String] = None,
    val htm: String = "POST",
    val htu: Option[String] = None,
    val clientAttestation: Option[String] = None,
    val clientAttestationPop: Option[String] = None
) {

  /** The credential of the client application extracted from the `Authorization` header: the client ID and the client
    * secret, where available.
    */
  private[token] def clientCredentials: (id: Option[String], secret: Option[String]) = {
    val parsed = authorization.map(BasicCredentials.parse(_))
    (id = parsed.flatMap(c => Option(c.getUserId)), secret = parsed.flatMap(c => Option(c.getPassword)))
  }

  override def toString: String = "TokenRequestParams([redacted])"
}

/** Request options for the Authlete APIs that one token request can call.
  *
  * @param token
  *   The request options for the `/auth/token` API.
  * @param tokenIssue
  *   The request options for the `/auth/token/issue` API.
  * @param tokenFail
  *   The request options for the `/auth/token/fail` API.
  */
final case class TokenRequestOptions(
    token: RequestOptions = RequestOptions.Empty,
    tokenIssue: RequestOptions = RequestOptions.Empty,
    tokenFail: RequestOptions = RequestOptions.Empty
) derives CanEqual
