package wag.model

import com.github.plokhotnyuk.jsoniter_scala.core.writeToString
import munit.FunSuite

class IssuerMetadataSuite extends FunSuite {

  private val metadata = IssuerMetadata("https://platform.example", "https://platform.example/jwks")
  private val json     = """{"issuer":"https://platform.example","jwks_uri":"https://platform.example/jwks"}"""

  test("it is written with the RFC 8414 field names, and read back") {
    assertEquals(writeToString(metadata), json)
    assertEquals(IssuerMetadata.parse(json), Right(metadata))
  }

  test("other fields are skipped") {
    assertEquals(IssuerMetadata.parse(json.replace("{", """{"x":{"y":[1,null]},""")), Right(metadata))
  }

  test("a missing field, a repeated field and a body that is not JSON are refused") {
    assert(IssuerMetadata.parse("""{"issuer":"https://platform.example"}""").left.exists(_.contains("jwks_uri")))
    assert(IssuerMetadata.parse(json.replace("{", """{"issuer":"https://other.example",""")).isLeft)
    assert(IssuerMetadata.parse("<html>").isLeft)
  }

  test("the error does not contain the body") {
    val error = IssuerMetadata.parse("<html>secret</html>").left.getOrElse("")
    assert(error.nonEmpty)
    assert(!error.contains("secret") && !error.contains("\n"), error)
  }
}
