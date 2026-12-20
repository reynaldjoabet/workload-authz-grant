package wag.model

import com.nimbusds.jose.JWSAlgorithm
import io.github.iltotore.iron.*
import io.github.iltotore.iron.constraint.all.*
import scala.concurrent.duration.{FiniteDuration, TimeUnit}

// All of these are subtypes of String or Int, so they can be used as one without `.value`. The reverse needs a check, and
// no refined type can be used as another. See docs/refined-types.md.

/** The issuer identifier of a WIP or an AS. Compared to `iss` and `aud` by simple string comparison, so it is kept
  * exactly as written.
  */
type IssuerId = IssuerId.T
object IssuerId extends RefinedSubtype[String, IssuerUrlConstraint] {
  given CanEqual[T, T] = CanEqual.derived
}

/** An https URL, e.g. a token endpoint or a JWK Set URL. */
type HttpsUrl = HttpsUrl.T
object HttpsUrl extends RefinedSubtype[String, HttpsUrlConstraint] {
  given CanEqual[T, T] = CanEqual.derived
}

/** A resource indicator (RFC 8707). */
type ResourceUri = ResourceUri.T
object ResourceUri extends RefinedSubtype[String, ResourceUriConstraint] {
  given CanEqual[T, T] = CanEqual.derived
}

/** The Agent Identifier carried in `sub`: opaque, unique within one WIP, never reassigned, compared case-sensitively
  * (section 4).
  */
type AgentId = AgentId.T
object AgentId extends RefinedSubtype[String, Not[Blank]] {
  given CanEqual[T, T] = CanEqual.derived
}

/** A `jti`: unique within one WIP registration, and never interpreted outside it (section 6.1). */
type JwtId = JwtId.T
object JwtId extends RefinedSubtype[String, MinLength[1]] {
  given CanEqual[T, T] = CanEqual.derived
}

/** The AS's local name for one WIP registration. It has no `/`, because access tokens name an Agent as
  * `<registration>/<agent sub>`: with the first `/` always ending the registration, two Agents never share a name.
  */
type RegistrationId = RegistrationId.T
object RegistrationId
    extends RefinedSubtype[String, Not[Blank] & DescribedAs[Match["[^/]+"], "Should not contain a slash"]] {
  given CanEqual[T, T] = CanEqual.derived
}

/** The `assertion` parameter of a token request: a signed JWT in compact form (RFC 7515 section 7.1), three non-empty
  * base64url parts. Only the shape is checked here; whether to trust it is up to
  * [[wag.server.validation.WagValidator]].
  *
  * It prints as is, and it is a bearer credential: keep it out of logs.
  */
type Assertion = Assertion.T
object Assertion
    extends RefinedSubtype[
      String,
      DescribedAs[Match["[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+"], "Should be a signed JWT in compact form"]
    ] {
  given CanEqual[T, T] = CanEqual.derived
}

/** The name of a JWT claim. */
type ClaimName = ClaimName.T
object ClaimName extends RefinedSubtype[String, Not[Blank]] {
  given CanEqual[T, T] = CanEqual.derived
}

/** A claim name that authorization policy may read. `nickname` is excluded by the type: it MUST NOT be used in
  * authorization decisions (section 10).
  */
type PolicyClaimName = PolicyClaimName.T
object PolicyClaimName
    extends RefinedSubtype[
      String,
      Not[Blank] & DescribedAs[Not[StrictEqual["nickname"]], "nickname MUST NOT be used for authorization"]
    ] {
  given CanEqual[T, T] = CanEqual.derived
}

/** Display name of an Agent. Issuers SHOULD keep it to 64 characters (section 5.1). */
type Nickname = Nickname.T
object Nickname extends RefinedSubtype[String, MaxLength[64]] {
  given CanEqual[T, T] = CanEqual.derived

  /** Recipients MAY truncate an over-long nickname. */
  def truncate(value: String): Nickname = assume(value.take(64))
}

/** One OAuth scope, such as `tickets:read`. RFC 6749 section 3.3 calls it a `scope-token`:
  * `1*( %x21 / %x23-5B / %x5D-7E )`. The `scope` parameter and claim hold a set of them, separated by spaces.
  */
type Scope = Scope.T
object Scope extends RefinedSubtype[String, Match["[\\x21\\x23-\\x5B\\x5D-\\x7E]+"]] {
  given CanEqual[T, T] = CanEqual.derived

  /** A space-separated scope string. It must name at least one scope (RFC 6749 section 3.3), so that an empty string is
    * never mistaken for "no scope was specified".
    */
  def parse(scope: String): Either[String, Set[Scope]] =
    scope.split(' ').iterator.filter(_.nonEmpty).toList match {
      case Nil    => Left("Should name at least one scope")
      case tokens => tokens.traverseEither(either).map(_.toSet)
    }

  def render(scopes: Set[Scope]): String =
    scopes.toList.sorted[String].mkString(" ")

  extension [A](as: List[A]) {
    private def traverseEither[B](f: A => Either[String, B]): Either[String, List[B]] =
      as.foldRight[Either[String, List[B]]](Right(Nil)) { (a, acc) =>
        for { b <- f(a); bs <- acc } yield b :: bs
      }
  }
}

/** How many new Agents a registration accepts on first assertion (section 10). */
type AgentLimit = AgentLimit.T
object AgentLimit extends RefinedSubtype[Int, Positive] {
  given CanEqual[T, T] = CanEqual.derived
}

/** A positive byte count. */
type ByteLimit = ByteLimit.T
object ByteLimit extends RefinedSubtype[Int, Positive] {
  given CanEqual[T, T] = CanEqual.derived
}

// Iron checks only literals while compiling, and `30.seconds` is a method call. So the duration types take the length
// and the unit apart, `PositiveDuration(30, SECONDS)`, and check the length while compiling. A duration known only at
// run time, e.g. read from a config file, goes through `either`, so a bad setting fails at start-up.

/** A duration longer than zero, e.g. a timeout or a lifetime. */
type PositiveDuration = PositiveDuration.T
object PositiveDuration extends RefinedSubtype[FiniteDuration, PositiveDurationConstraint] {

  /** `PositiveDuration(30, SECONDS)`; `PositiveDuration(0, SECONDS)` does not compile. The length must be a literal.
    * (Not a `Long :| Positive` parameter: that would make callers import iron for the literal to convert.)
    */
  inline def apply(inline length: Long, unit: TimeUnit): PositiveDuration =
    inline if (length > 0L) assume(FiniteDuration(length, unit))
    else compiletime.error("Should be longer than zero; use PositiveDuration.either for a value known only at run time")
}

/** A duration of zero or more, e.g. a clock skew or a cache lifetime, where zero turns it off. */
type NonNegativeDuration = NonNegativeDuration.T
object NonNegativeDuration extends RefinedSubtype[FiniteDuration, NonNegativeDurationConstraint] {

  /** `NonNegativeDuration(30, SECONDS)`; `NonNegativeDuration(-1, SECONDS)` does not compile. The length must be a
    * literal.
    */
  inline def apply(inline length: Long, unit: TimeUnit): NonNegativeDuration =
    inline if (length >= 0L) assume(FiniteDuration(length, unit))
    else compiletime.error("Should not be negative; use NonNegativeDuration.either for a value known only at run time")
}

/** The signing algorithms an AS accepts on a WAG: at least one, all of them public-key. */
type AllowedAlgorithms = AllowedAlgorithms.T
object AllowedAlgorithms extends RefinedSubtype[Set[JWSAlgorithm], AsymmetricAlgorithmsConstraint] {

  /** The RS, PS and ES families. */
  val Asymmetric: Set[JWSAlgorithm] = Set(
    JWSAlgorithm.ES256,
    JWSAlgorithm.ES384,
    JWSAlgorithm.ES512,
    JWSAlgorithm.RS256,
    JWSAlgorithm.RS384,
    JWSAlgorithm.RS512,
    JWSAlgorithm.PS256,
    JWSAlgorithm.PS384,
    JWSAlgorithm.PS512
  )

  /** Every one of [[Asymmetric]], which meets the constraint by definition (a test checks it). */
  val all: AllowedAlgorithms = assume(Asymmetric)
}
