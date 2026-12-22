package wag.server.metadata

import com.github.plokhotnyuk.jsoniter_scala.core.*
import com.github.plokhotnyuk.jsoniter_scala.macros.*
import io.github.iltotore.iron.jsoniter.given

import wag.Wag
import wag.model.{HttpsUrl, IssuerId}
import wag.server.AuthorizationServerConfig

/** Authorization server metadata (RFC 8414) advertising WAG support (section 8). Listing the WAG profile requires
  * listing the jwt-bearer grant type too.
  */
final case class AuthorizationServerMetadata(
    issuer: IssuerId,
    tokenEndpoint: HttpsUrl,
    grantTypesSupported: List[String],
    authorizationGrantProfilesSupported: List[String],
    jwksUri: Option[HttpsUrl]
) derives CanEqual

object AuthorizationServerMetadata {
  given codec: JsonValueCodec[AuthorizationServerMetadata] =
    JsonCodecMaker.make(CodecMakerConfig.withFieldNameMapper(JsonCodecMaker.enforce_snake_case))

  def from(config: AuthorizationServerConfig, jwksUri: Option[HttpsUrl] = None): AuthorizationServerMetadata =
    AuthorizationServerMetadata(
      issuer = config.issuer,
      tokenEndpoint = config.tokenEndpoint,
      grantTypesSupported = List(Wag.GrantType),
      authorizationGrantProfilesSupported = List(Wag.GrantProfile),
      jwksUri = jwksUri
    )
}
