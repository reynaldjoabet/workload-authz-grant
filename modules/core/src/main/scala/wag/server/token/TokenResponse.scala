package wag.server.token

import wag.model.Scope

/** A successful token response. There is no refresh token: the AS MUST NOT issue one for this grant (section 5).
  */
final case class TokenResponse(accessToken: AccessToken, expiresIn: Long, scope: Set[Scope]) {
  val tokenType: String = "Bearer"
}

object TokenResponse {
  private[wag] def from(issued: IssuedAccessToken): TokenResponse =
    TokenResponse(issued.token, issued.expiresInSeconds, issued.scope)
}
