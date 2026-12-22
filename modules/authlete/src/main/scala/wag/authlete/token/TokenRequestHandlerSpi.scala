package wag.authlete.token

import com.authlete.common.dto.{Property, TokenResponse}
import scala.annotation.unused
import zio.http.{Headers, Response}
import zio.{IO, UIO, ULayer, ZIO, ZLayer}

import wag.authlete.AuthleteError
import wag.authlete.model.Subject

/** What the application adds to [[TokenRequestHandler]] (service provider interface). Every method has a default that
  * supports nothing, so override only what the authorization server supports.
  *
  * '''Workload Authorization Grant needs none of them:''' Authlete checks the WAG and issues the access token itself.
  */
trait TokenRequestHandlerSpi {

  /** Authenticate an end-user.
    *
    * This method is called only when Resource Owner Password Credentials Grant (RFC 6749 section 4.3) was used.
    * Therefore, if you have no mind to support Resource Owner Password Credentials, always return None. In typical
    * cases, you don't have to support it.
    *
    * @param username
    *   The value of `username` parameter in the token request.
    * @param password
    *   The value of `password` parameter in the token request.
    * @return
    *   The subject (= unique identifier) of the authenticated end-user. If the pair of `username` and `password` is
    *   invalid, None should be returned.
    */
  def authenticateUser(@unused username: String, @unused password: String): UIO[Option[Subject]] = ZIO.none

  /** Get extra properties to associate with an access token.
    *
    * Extra properties returned from this method will appear as top-level entries in a JSON response from an
    * authorization server as shown in RFC 6749 section 5.1, Successful Response. The names that RFC 6749 and OpenID
    * Connect Core 1.0 reserve, such as `access_token` and `scope`, would be ignored on the server side.
    *
    * @return
    *   Extra properties. If the list is empty, any extra property will not be associated.
    */
  def properties: UIO[List[Property]] = ZIO.succeed(Nil)

  /** Handle a token exchange request (RFC 8693).
    *
    * RFC 8693 is very flexible. In other words, the specification does not define details that are necessary for secure
    * token exchange. Therefore, implementations have to complement the specification with their own rules: (1) validate
    * the information based on them, (2) generate a token (e.g. an access token) using the information, and (3) prepare
    * a token response that conforms to section 2.2 of RFC 8693.
    *
    * @param tokenResponse
    *   A response from Authlete's `/auth/token` API.
    * @param headers
    *   HTTP headers that should be included in the token response, for example `DPoP-Nonce` (RFC 9449 section 8).
    * @return
    *   A response from the token endpoint. If it is None, [[TokenRequestHandler]] will generate `400 Bad Request` with
    *   `{"error":"unsupported_grant_type"}`.
    */
  def tokenExchange(
      @unused tokenResponse: TokenResponse,
      @unused headers: Headers
  ): IO[AuthleteError, Option[Response]] = ZIO.none

  /** Handle a token request that uses the grant type `urn:ietf:params:oauth:grant-type:jwt-bearer` (RFC 7523) and is
    * '''not''' a Workload Authorization Grant.
    *
    * The grant type utilizes a JWT as an authorization grant, but the specification does not define how to obtain the
    * key whereby to verify the signature of the JWT. Therefore, each deployment has to define their own rules which are
    * necessary to determine the key for signature verification. '''Authlete has not verified the signature:'''
    * implementations are supposed to (1) validate the authorization grant (= the JWT specified by the `assertion`
    * request parameter), (2) generate an access token, and (3) prepare a token response that conforms to RFC 6749.
    *
    * @param tokenResponse
    *   A response from Authlete's `/auth/token` API.
    * @param headers
    *   HTTP headers that should be included in the token response.
    * @return
    *   A response from the token endpoint. If it is None, [[TokenRequestHandler]] will generate `400 Bad Request` with
    *   `{"error":"unsupported_grant_type"}`.
    */
  def jwtBearer(@unused tokenResponse: TokenResponse, @unused headers: Headers): IO[AuthleteError, Option[Response]] =
    ZIO.none

  /** Handle a token request that complies with OpenID Connect Native SSO for Mobile Apps 1.0 (also known as "Native
    * SSO"). The implementation should validate the session ID and device secret, and call Authlete's `/nativesso` API.
    *
    * @param tokenResponse
    *   A response from Authlete's `/auth/token` API.
    * @param headers
    *   HTTP headers that should be included in the token response.
    * @return
    *   A response from the token endpoint. If it is None, [[TokenRequestHandler]] will generate `400 Bad Request` with
    *   `invalid_grant`.
    */
  def nativeSso(@unused tokenResponse: TokenResponse, @unused headers: Headers): IO[AuthleteError, Option[Response]] =
    ZIO.none
}

object TokenRequestHandlerSpi {

  /** Supports nothing beyond what Authlete does by itself. Enough for Workload Authorization Grant. */
  val none: ULayer[TokenRequestHandlerSpi] = ZLayer.succeed(new TokenRequestHandlerSpi {})
}
