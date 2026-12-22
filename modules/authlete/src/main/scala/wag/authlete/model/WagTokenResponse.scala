package wag.authlete.model

import com.authlete.common.dto.TokenResponse

/** `JWT_BEARER` + Workload Authorization Grant: the response of Authlete's `/auth/token` API when a WAG was presented.
  *
  * When the value of `action` is `JWT_BEARER` and the value of `wagUsed` is `true`, it indicates that Workload
  * Authorization Grant (WAG) was used.
  *
  * In this case, Authlete issues an access token that is not associated with any OAuth client but is associated with a
  * workload (also referred to as AI agent in the WAG context). Therefore, client information is not available, but
  * instead, workload information is available through [[workload]].
  *
  * Most of the validation steps performed on Authlete side are the same as those performed for usual JWT Authorization
  * Grant. Additional validation steps for WAG are as follows:
  *
  *   1. Confirm that the `aud` claim in the assertion holds a single value (meaning that an error is reported if the
  *      value of the `aud` claim is a JSON array and the size of the array is 2 or greater).
  *   1. Confirm that the assertion contains the `iat` claim and the current time is equal to or after the time
  *      indicated by the claim.
  *   1. Confirm that the assertion contains the `jti` claim and its value is a JSON string.
  *   1. Confirm that the `iss` claim in the assertion matches the identifier of a registered Workload Identity Provider
  *      (see [[WagServiceConfig.workloadIdentityProviders]]).
  *   1. Confirm that the assertion contains the claim specified by the `tenantClaimName` property of the Workload
  *      Identity Provider (see [[WorkloadIdentityProvider.tenantClaimName]]). If the `tenantClaimName` is not set or an
  *      empty string, this check is not performed.
  *   1. Confirm that the value of the `nickname` claim is a JSON string if the assertion contains the claim.
  *   1. Confirm that the value of the `scope` claim is a JSON string if the assertion contains the claim.
  *   1. Verify the signature of the assertion.
  *
  * The major behavior differences between usual JWT Authorization Grant and Workload Authorization Grant are as
  * follows:
  *
  *   - The signature of the assertion is verified.
  *   - An access token is issued.
  *
  * If `action` is `JWT_BEARER` and `wagUsed` is `true`, you can construct a token response with the `responseContent`
  * like below:
  *
  * {{{
  * HTTP/1.1 200 OK
  * Content-Type: application/json
  * Cache-Control: no-store
  * Pragma: no-cache
  *
  * (The value returned from getResponseContent())
  * }}}
  *
  * [[wag.authlete.token.TokenRequestHandler]] does that.
  *
  * @param workload
  *   The workload-identifying information. This information is available when the access token was issued using the
  *   Workload Authorization Grant (WAG).
  */
final case class WagTokenResponse(workload: Workload) derives CanEqual

object WagTokenResponse {

  /** None if Workload Authorization Grant was not used (`wagUsed`). If the token request succeeded and it was,
    * information about the workload is available through the `workload` property.
    */
  def from(response: TokenResponse): Option[Either[String, WagTokenResponse]] =
    Option.when(response.isWagUsed) {
      Option(response.getWorkload).toRight("workload is missing").flatMap(Workload.from).map(WagTokenResponse(_))
    }
}
