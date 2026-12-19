package wag.model

import com.nimbusds.jose.jwk.{JWK, JWKSet, RSAKey}
import io.github.iltotore.iron.*
import scala.jdk.CollectionConverters.*

/** A JWK Set whose RSA keys all have at least [[VerificationKeys.MinRsaBits]] bits.
  *
  * The JWT library verifies signatures from smaller keys without complaint, and whoever can factor such a key can forge
  * WAGs. A subtype of `JWKSet`. It says nothing about how the keys were generated: a full-size key can still be
  * guessable, which its size does not show.
  */
type VerificationKeys = VerificationKeys.T
object VerificationKeys extends RefinedSubtype[JWKSet, StrongKeysConstraint] {

  /** RFC 7518 sections 3.3 and 3.5: RS and PS signatures MUST use a key of 2048 bits or larger. */
  val MinRsaBits: Int = 2048

  /** The set without its weak keys, for sets fetched from a WIP: one old key should not stop the others from working. A
    * set with nothing but weak keys is an error.
    */
  def dropWeak(set: JWKSet): Either[String, VerificationKeys] = {
    val (strong, weak) = set.getKeys.asScala.toList.partition(isStrong)
    if (strong.isEmpty && weak.nonEmpty) Left(s"every key is an RSA key under $MinRsaBits bits")
    else either(new JWKSet(strong.asJava))
  }

  private[model] def isStrong(key: JWK): Boolean = key match {
    // Not RSAKey.size, which counts leading zero bytes and so can be inflated by padding.
    case rsa: RSAKey => rsa.getModulus.decodeToBigInteger.bitLength >= MinRsaBits
    case _           => true
  }

  private[model] def allStrong(set: JWKSet): Boolean = set.getKeys.asScala.forall(isStrong)
}

/** No RSA key smaller than RFC 7518 allows. */
final class StrongKeysConstraint

object StrongKeysConstraint {
  given Constraint[JWKSet, StrongKeysConstraint] with {
    override inline def test(inline value: JWKSet): Boolean = VerificationKeys.allStrong(value)
    override inline def message: String                     = "RSA keys should have at least 2048 bits"
  }
}
