package wag.model

import com.nimbusds.jose.jwk.{Curve, ECKey, JWK, JWKSet, KeyOperation, KeyUse, RSAKey}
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

  /** Larger RSA keys are refused in fetched sets: each verification costs time that grows with the modulus, and a WIP
    * (or whoever controls its `jwks_uri`) should not be able to make every forged assertion expensive.
    */
  val MaxRsaBits: Int = 16384

  /** The public exponent is 65537 in practice. A huge one makes verification arbitrarily slow. */
  val MaxRsaExponentBits: Int = 32

  /** A fetched set with more keys than this is refused: a WIP rotates through two or three. */
  val MaxKeys: Int = 100

  /** The curves of the ES algorithms in [[AllowedAlgorithms]]. */
  val SupportedCurves: Set[Curve] = Set(Curve.P_256, Curve.P_384, Curve.P_521)

  /** The keys of a fetched set that can verify a WAG, without their private parts, for sets fetched from a WIP. One old
    * or unusable key should not stop the others from working, but a set with no usable key is an error: the resolver
    * then keeps the keys it fetched before, for as long as `maxStale` allows, instead of replacing them with none.
    *
    * Usable means: an RSA key of [[MinRsaBits]] to [[MaxRsaBits]] bits or an EC key on one of [[SupportedCurves]],
    * whose `use` (if any) is `sig` and whose `key_ops` (if any) include `verify` (RFC 7517 section 4.2 and 4.3).
    */
  def dropWeak(set: JWKSet): Either[String, VerificationKeys] = {
    val all = set.getKeys.asScala.toList
    if (all.size > MaxKeys) Left(s"the set has ${all.size} keys, more than the $MaxKeys accepted")
    else {
      val usable = all.filter(isUsable).map(_.toPublicJWK)
      if (usable.isEmpty && all.isEmpty) Left("the set has no keys")
      else if (usable.isEmpty)
        Left(s"no key in the set can verify signatures (RSA keys need at least $MinRsaBits bits)")
      else either(JWKSet(usable.asJava))
    }
  }

  private[model] def isStrong(key: JWK): Boolean = key match {
    // Not RSAKey.size, which counts leading zero bytes and so can be inflated by padding.
    case rsa: RSAKey => rsa.getModulus.decodeToBigInteger.bitLength >= MinRsaBits
    case _           => true
  }

  /** Whether a key can verify a WAG signature, and is cheap enough to try. */
  private[wag] def isUsable(key: JWK): Boolean = {
    val forSignatures = Option(key.getKeyUse).forall(KeyUse.SIGNATURE.equals)
    val verifies      = Option(key.getKeyOperations).forall(_.contains(KeyOperation.VERIFY))
    val typeOk        = key match {
      case rsa: RSAKey =>
        val bits = rsa.getModulus.decodeToBigInteger.bitLength
        bits >= MinRsaBits && bits <= MaxRsaBits &&
        rsa.getPublicExponent.decodeToBigInteger.bitLength <= MaxRsaExponentBits
      case ec: ECKey => SupportedCurves.contains(ec.getCurve)
      case _         => false
    }
    forSignatures && verifies && typeOk
  }

  private[model] def allStrong(set: JWKSet): Boolean = set.getKeys.asScala.forall(isStrong)
}

/** No RSA key smaller than RFC 7518 allows. */
final class StrongKeysConstraint

object StrongKeysConstraint {
  given Constraint[JWKSet, StrongKeysConstraint] {
    override inline def test(inline value: JWKSet): Boolean = VerificationKeys.allStrong(value)
    override inline def message: String                     = "RSA keys should have at least 2048 bits"
  }
}
