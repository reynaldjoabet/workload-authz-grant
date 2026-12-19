package wag.model

import com.nimbusds.jose.jwk.{JWKSet, RSAKey}
import com.nimbusds.jose.util.Base64URL
import munit.FunSuite
import scala.jdk.CollectionConverters.*

import wag.testkit.Fixtures.*
class VerificationKeysSuite extends FunSuite {

  private def kids(set: JWKSet): List[String] = set.getKeys.asScala.toList.map(_.getKeyID)

  test("RSA keys need at least 2048 bits; EC keys are unaffected") {
    assert(VerificationKeys.either(new JWKSet(rsaKey("r512", 512))).isLeft)
    assert(VerificationKeys.either(new JWKSet(rsaKey("r1024", 1024))).isLeft)
    assert(VerificationKeys.either(new JWKSet(rsaKey("r2048", 2048))).isRight)
    assert(VerificationKeys.either(new JWKSet(wipKey.toPublicJWK)).isRight)
  }

  test("padding the modulus with zero bytes does not hide a small key") {
    val small  = rsaKey("padded", 1024)
    val padded = new RSAKey.Builder(
      Base64URL.encode(Array.fill[Byte](128)(0) ++ small.getModulus.decode()),
      small.getPublicExponent
    ).build()
    assertEquals(padded.size, 2048) // what the JWT library reports
    assert(VerificationKeys.either(new JWKSet(padded)).isLeft)
  }

  test("dropWeak keeps the strong keys and refuses a set with none") {
    val weak  = rsaKey("weak", 1024)
    val mixed = new JWKSet(List(weak, rsaKey("strong", 2048), wipKey.toPublicJWK).asJava)
    assertEquals(VerificationKeys.dropWeak(mixed).map(kids), Right(List("strong", "key-2026-10")))
    assert(VerificationKeys.dropWeak(new JWKSet(weak)).isLeft)
  }
}
