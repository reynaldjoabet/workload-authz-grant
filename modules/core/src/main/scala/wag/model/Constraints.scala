package wag.model

import com.nimbusds.jose.JWSAlgorithm
import io.github.iltotore.iron.*
import io.github.iltotore.iron.constraint.all.*
import java.time.LocalDate
import java.util.UUID
import scala.annotation.unused
import scala.concurrent.duration.{Duration, FiniteDuration}

/** An https URL with a host and no fragment. */
final class HttpsUrlConstraint

object HttpsUrlConstraint {
  given Constraint[String, HttpsUrlConstraint] {
    override inline def test(inline value: String): Boolean = UriChecks.checkHttpsUrl(value)
    override inline def message: String                     = "Should be an https URL with a host and no fragment"
  }
}

/** An issuer identifier: an https URL with no query or fragment (RFC 8414 section 2). */
final class IssuerUrlConstraint

object IssuerUrlConstraint {
  given Constraint[String, IssuerUrlConstraint] {
    override inline def test(inline value: String): Boolean = UriChecks.checkIssuerUrl(value)
    override inline def message: String = "Should be an https URL with a host and no query or fragment"
  }
}

/** A `resource` value: an absolute URI without a fragment (RFC 8707 section 2). */
final class ResourceUriConstraint

object ResourceUriConstraint {
  given Constraint[String, ResourceUriConstraint] {
    override inline def test(inline value: String): Boolean = UriChecks.checkResourceUri(value)
    override inline def message: String                     = "Should be an absolute URI without a fragment"
  }
}

/** Iron's `Positive0` (zero or more) for durations: iron defines it for numbers only. */
private[wag] given positive0Duration: Constraint[FiniteDuration, Positive0] {
  override inline def test(inline value: FiniteDuration): Boolean = value >= Duration.Zero
  override inline def message: String                             = "Should not be negative"
}

/** At least one algorithm, and only public-key ones: an AS never shares a secret with a WIP. */
final class AsymmetricAlgorithmsConstraint

object AsymmetricAlgorithmsConstraint {
  given Constraint[Set[JWSAlgorithm], AsymmetricAlgorithmsConstraint] {
    override inline def test(inline value: Set[JWSAlgorithm]): Boolean =
      value.nonEmpty && value.subsetOf(AllowedAlgorithms.Asymmetric)
    override inline def message: String = "Should name at least one algorithm, and only RS, PS or ES ones"
  }
}

/** Iron's `Length` (and so `MinLength` and `FixedLength`) for bytes that cannot be changed: iron defines it for
  * `Array`.
  */
private[wag] final class BytesLength[C, Impl <: Constraint[Int, C]] extends Constraint[IArray[Byte], Length[C]] {
  override inline def test(inline value: IArray[Byte]): Boolean = compiletime.summonInline[Impl].test(value.length)
  override inline def message: String = "Length: (" + compiletime.summonInline[Impl].message + ")"
}

private[wag] inline given bytesLength[C, Impl <: Constraint[Int, C]](using
    @unused inline impl: Impl
): BytesLength[C, Impl] =
  BytesLength()

/** A version 7 UUID (RFC 9562 section 5.7), as PostgreSQL's `uuidv7()` makes. */
final class UuidV7Constraint

object UuidV7Constraint {
  given Constraint[UUID, UuidV7Constraint] {
    override inline def test(inline value: UUID): Boolean = isUuidV7(value)
    override inline def message: String                   = "Should be a version 7 UUID"
  }

  // Variant 2 is the one RFC 9562 defines; `version` means nothing for the others.
  def isUuidV7(value: UUID): Boolean = value.variant == 2 && value.version == 7
}

/** A date from 1900 on. */
final class BirthDateConstraint

object BirthDateConstraint {
  given Constraint[LocalDate, BirthDateConstraint] {
    override inline def test(inline value: LocalDate): Boolean = value.getYear >= 1900
    override inline def message: String                        = "Should not be before 1900"
  }
}

// Rules that several types in package.scala share.

/** An identifier we choose ourselves. Our own rule. */
private[wag] type Slug =
  DescribedAs[
    Match["[a-z][a-z0-9-]{0,63}"],
    "Should be 1 to 64 lower-case letters, digits or '-', starting with a letter"
  ]

/** `1*VSCHAR` of RFC 6749 appendix A: printable ASCII and spaces. */
private[wag] type VisibleAscii = DescribedAs[Match["[\\x20-\\x7E]+"], "Should be printable ASCII, and not empty"]

/** `1*UNICODECHARNOCRLF` of RFC 6749 appendix A: any text on one line, without control characters below U+0080. */
private[wag] type OneLine =
  DescribedAs[
    Match["[\\x09\\x20-\\x7E\\x{80}-\\x{D7FF}\\x{E000}-\\x{FFFD}\\x{10000}-\\x{10FFFF}]+"],
    "Should be one line of text, and not empty"
  ]

/** Base64url without padding (RFC 7515 section 2), and not empty. One character left over after groups of four cannot
  * be the end of any bytes. `*+` keeps the regex from using the stack for each group, so long text is safe.
  */
private[wag] type Base64UrlText =
  DescribedAs[
    Match["(?=.)(?:[A-Za-z0-9_-]{4})*+(?:[A-Za-z0-9_-]{2,3})?"],
    "Should be base64url without padding, and not empty"
  ]

/** `1*cookie-octet` of RFC 6265 section 4.1.1. */
private[wag] type CookieValue =
  DescribedAs[
    Match["[\\x21\\x23-\\x2B\\x2D-\\x3A\\x3C-\\x5B\\x5D-\\x7E]+"],
    "Should be a cookie value without quotes, and not empty"
  ]

/** Letters of any script with their accents, and the signs names are written with. Our own rule. One letter is enough,
  * because there are names that short.
  */
private[wag] type PersonName =
  DescribedAs[
    Match["\\p{L}[\\p{L}\\p{M} .'\u2019-]{0,99}"],
    "Should be 1 to 100 letters, spaces, '-', '.' or apostrophes, starting with a letter"
  ]

/** 43 to 128 `unreserved` characters (RFC 7636 sections 4.1 and 4.2). */
private[wag] type PkceText =
  DescribedAs[Match["[A-Za-z0-9._~-]{43,128}"], "Should be 43 to 128 letters, digits, '-', '.', '_' or '~'"]

/** Three non-empty base64url parts (RFC 7515 section 7.1). */
private[wag] type CompactJws =
  DescribedAs[Match["[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+"], "Should be a signed JWT in compact form"]

/** 4 to 10 digits. Our own rule. */
private[wag] type OneTimeDigits = DescribedAs[Match["[0-9]{4,10}"], "Should be 4 to 10 digits"]

/** `1*NQCHAR` of RFC 6749 appendix A. */
private[wag] type ScopeText =
  DescribedAs[
    Match["[\\x21\\x23-\\x5B\\x5D-\\x7E]+"],
    "Should be printable ASCII without spaces, quotes or backslashes, and not empty"
  ]

/** Names separated by `:`. Our own rule. */
private[wag] type PermissionText =
  MaxLength[128] &
    DescribedAs[Match["[a-z][a-z0-9_-]*+(?::[a-z][a-z0-9_-]*+)*+"], "Should be lower-case names separated by ':'"]
