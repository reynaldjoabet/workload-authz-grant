package wag.server.metadata

import com.github.plokhotnyuk.jsoniter_scala.core.*
import munit.FunSuite

import wag.model.*
import wag.testkit.Fixtures.*

class AuthorizationServerMetadataSuite extends FunSuite {

  private val jwksUri  = HttpsUrl("https://as.saas.example/jwks")
  private val metadata = AuthorizationServerMetadata.from(config, Some(jwksUri))

  test("the URLs are written as plain strings and read back") {
    val json = writeToString(metadata)
    assert(json.contains(s""""jwks_uri":"$jwksUri""""), json)
    assert(json.contains(s""""issuer":"${config.issuer}""""), json)
    assert(json.contains(""""response_types_supported":[]"""), json)
    assert(json.contains(""""token_endpoint_auth_methods_supported":["none"]"""), json)
    assertEquals(readFromString[AuthorizationServerMetadata](json), metadata)
  }

  test("a jwks_uri that is not an https URL cannot be published") {
    assertEquals(
      compileErrors("""AuthorizationServerMetadata.from(config, Some(HttpsUrl("https://as.example/jwks")))"""),
      ""
    )
    assert(compileErrors("""AuthorizationServerMetadata.from(config, Some(HttpsUrl("htp:/typo")))""").nonEmpty)
    assert(compileErrors("""AuthorizationServerMetadata.from(config, Some("https://as.example/jwks"))""").nonEmpty)
  }

  test("a document with a bad URL is refused when read") {
    val json = writeToString(metadata).replace(jwksUri, "http://as.saas.example/jwks")
    val _    = intercept[JsonReaderException](readFromString[AuthorizationServerMetadata](json))
  }
}
