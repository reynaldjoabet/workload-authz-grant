package wag.model

import com.nimbusds.jose.jwk.{JWKSet, RSAKey}
import com.nimbusds.jose.util.Base64URL
import munit.FunSuite
import scala.jdk.CollectionConverters.*

import wag.testkit.Fixtures.*
class VerificationKeysSuite extends FunSuite {

  private def kids(set: JWKSet): List[String] = set.getKeys.asScala.toList.map(_.getKeyID)

  test("RSA keys need at least 2048 bits; EC keys are unaffected") {
    assert(VerificationKeys.either(JWKSet(rsaKey("r512", 512))).isLeft)
    assert(VerificationKeys.either(JWKSet(rsaKey("r1024", 1024))).isLeft)
    assert(VerificationKeys.either(JWKSet(rsaKey("r2048", 2048))).isRight)
    assert(VerificationKeys.either(JWKSet(wipKey.toPublicJWK)).isRight)
  }

  test("padding the modulus with zero bytes does not hide a small key") {
    val small  = rsaKey("padded", 1024)
    val padded = RSAKey
      .Builder(
        Base64URL.encode(Array.fill[Byte](128)(0) ++ small.getModulus.decode()),
        small.getPublicExponent
      )
      .build()
    assertEquals(padded.size, 2048) // what the JWT library reports
    assert(VerificationKeys.either(JWKSet(padded)).isLeft)
  }

  test("dropWeak keeps the strong keys and refuses a set with none") {
    val weak  = rsaKey("weak", 1024)
    val mixed = JWKSet(List(weak, rsaKey("strong", 2048), wipKey.toPublicJWK).asJava)
    assertEquals(VerificationKeys.dropWeak(mixed).map(kids), Right(List("strong", "key-2026-10")))
    assert(VerificationKeys.dropWeak(JWKSet(weak)).isLeft)
    assert(VerificationKeys.dropWeak(JWKSet()).isLeft)
  }

  test("dropWeak drops encryption-only keys, strips private material, and caps key count") {
    import com.nimbusds.jose.jwk.{KeyOperation, KeyUse}
    import com.nimbusds.jose.jwk.gen.ECKeyGenerator
    import com.nimbusds.jose.jwk.Curve
    val encOnly = ECKeyGenerator(Curve.P_256).keyID("enc").keyUse(KeyUse.ENCRYPTION).generate().toPublicJWK
    val opsOnly = ECKeyGenerator(Curve.P_256)
      .keyID("ops")
      .keyOperations(Set(KeyOperation.ENCRYPT).asJava)
      .generate()
      .toPublicJWK
    val mixed = JWKSet(List(encOnly, opsOnly, wipKey).asJava)
    val kept  = valid(VerificationKeys.dropWeak(mixed))
    assertEquals(kids(kept), List("key-2026-10"))
    assert(!kept.getKeys.asScala.exists(_.isPrivate))
    assert(VerificationKeys.dropWeak(JWKSet(List(encOnly, opsOnly).asJava)).isLeft)

    val tooMany = JWKSet(List.fill(VerificationKeys.MaxKeys + 1)(wipKey.toPublicJWK).asJava)
    assert(VerificationKeys.dropWeak(tooMany).isLeft)
  }
}
