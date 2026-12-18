package wag.server.metadata

import io.circe.Json

import wag.Wag
import wag.server.AuthorizationServerConfig

/** Authorization server metadata (RFC 8414) advertising WAG support (section 8). Listing the WAG profile requires
  * listing the jwt-bearer grant type too.
  */
object AuthorizationServerMetadata {

  def json(config: AuthorizationServerConfig, jwksUri: Option[String] = None): Json =
    Json.fromFields(
      List(
        "issuer"                                 -> Json.fromString(config.issuer.value),
        "token_endpoint"                         -> Json.fromString(config.tokenEndpoint.value),
        "grant_types_supported"                  -> Json.arr(Json.fromString(Wag.GrantType)),
        "authorization_grant_profiles_supported" -> Json.arr(Json.fromString(Wag.GrantProfile))
      ) ++ jwksUri.map(u => "jwks_uri" -> Json.fromString(u))
    )
}
