package wag

import io.circe.Json

/** Authorization server metadata (RFC 8414) advertising WAG support (section 8). Listing the
  * WAG profile requires listing the jwt-bearer grant type too.
  */
object Metadata {

  def json(config: AsConfig, jwksUri: Option[String] = None): Json =
    Json.fromFields(
      List(
        "issuer"                                 -> Json.fromString(config.issuer.value),
        "token_endpoint"                         -> Json.fromString(config.tokenEndpoint.value),
        "grant_types_supported"                  -> Json.arr(Json.fromString(Wag.GrantType)),
        "authorization_grant_profiles_supported" -> Json.arr(Json.fromString(Wag.GrantProfile))
      ) ++ jwksUri.map(u => "jwks_uri" -> Json.fromString(u))
    )
}
