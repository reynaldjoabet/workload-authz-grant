package wag.server.metadata

import com.github.plokhotnyuk.jsoniter_scala.core.*
import com.github.plokhotnyuk.jsoniter_scala.macros.*

import wag.Wag
import wag.model.{HttpsUrl, IssuerId, given}
import wag.server.AuthorizationServerConfig

/** Authorization server metadata (RFC 8414) advertising WAG support (section 8). Listing the WAG profile requires
  * listing the jwt-bearer grant type too.
  *
  * @param responseTypesSupported
  *   REQUIRED by RFC 8414 section 2, and empty: this AS has no authorization endpoint
  * @param tokenEndpointAuthMethodsSupported
  *   `none`: no client authenticates at this token endpoint. Left out, RFC 8414 would make it `client_secret_basic`.
  */
final case class AuthorizationServerMetadata(
    issuer: IssuerId,
    tokenEndpoint: HttpsUrl,
    grantTypesSupported: List[String],
    authorizationGrantProfilesSupported: List[String],
    jwksUri: Option[HttpsUrl],
    responseTypesSupported: List[String] = Nil,
    tokenEndpointAuthMethodsSupported: List[String] = List("none")
) derives CanEqual

object AuthorizationServerMetadata {
  // Empty and default values are written too: response_types_supported must be there even when it is empty.
  given codec: JsonValueCodec[AuthorizationServerMetadata] =
    JsonCodecMaker.make(
      CodecMakerConfig
        .withFieldNameMapper(JsonCodecMaker.enforce_snake_case)
        .withTransientEmpty(false)
        .withTransientDefault(false)
    )

  def from(config: AuthorizationServerConfig, jwksUri: Option[HttpsUrl] = None): AuthorizationServerMetadata =
    AuthorizationServerMetadata(
      issuer = config.issuer,
      tokenEndpoint = config.tokenEndpoint,
      grantTypesSupported = List(Wag.GrantType),
      authorizationGrantProfilesSupported = List(Wag.GrantProfile),
      jwksUri = jwksUri
    )
}
