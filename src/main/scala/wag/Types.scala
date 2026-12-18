package wag

import io.github.iltotore.iron.*
import io.github.iltotore.iron.constraint.all.*

import java.net.URI
import scala.util.Try

// ------------------------------------------------------------------ constraints

/** An https URL with a host and no fragment. */
final class HttpsUrlConstraint

object HttpsUrlConstraint {
  given Constraint[String, HttpsUrlConstraint] with {
    override inline def test(inline value: String): Boolean = UriChecks.https(value, allowQuery = true)
    override inline def message: String = "Should be an https URL with a host and no fragment"
  }
}

/** An issuer identifier: an https URL with no query or fragment (RFC 8414 section 2). */
final class IssuerUrlConstraint

object IssuerUrlConstraint {
  given Constraint[String, IssuerUrlConstraint] with {
    override inline def test(inline value: String): Boolean = UriChecks.https(value, allowQuery = false)
    override inline def message: String = "Should be an https URL with a host and no query or fragment"
  }
}

/** A `resource` value: an absolute URI without a fragment (RFC 8707 section 2). */
final class ResourceUriConstraint

object ResourceUriConstraint {
  given Constraint[String, ResourceUriConstraint] with {
    override inline def test(inline value: String): Boolean = UriChecks.absoluteWithoutFragment(value)
    override inline def message: String = "Should be an absolute URI without a fragment"
  }
}

private[wag] object UriChecks {
  def https(value: String, allowQuery: Boolean): Boolean =
    Try(new URI(value)).toOption.exists { u =>
      "https".equals(u.getScheme) &&
      u.getHost != null && u.getHost.nonEmpty &&
      u.getRawFragment == null &&
      (allowQuery || u.getRawQuery == null)
    }

  def absoluteWithoutFragment(value: String): Boolean =
    Try(new URI(value)).toOption.exists(u => u.isAbsolute && u.getRawFragment == null)
}

// --------------------------------------------------------------------- types

/** The issuer identifier of a WIP or an AS. Compared to `iss` and `aud` by simple string
  * comparison, so it is kept exactly as written.
  */
type IssuerId = IssuerId.T
object IssuerId extends RefinedType[String, IssuerUrlConstraint] {
  given CanEqual[T, T] = CanEqual.derived
}

/** An https URL, e.g. a token endpoint or a JWK Set URL. */
type HttpsUrl = HttpsUrl.T
object HttpsUrl extends RefinedType[String, HttpsUrlConstraint] {
  given CanEqual[T, T] = CanEqual.derived
}

/** A resource indicator (RFC 8707). */
type ResourceUri = ResourceUri.T
object ResourceUri extends RefinedType[String, ResourceUriConstraint] {
  given CanEqual[T, T] = CanEqual.derived
}

/** The Agent Identifier carried in `sub`: opaque, unique within one WIP, never reassigned,
  * compared case-sensitively (section 4).
  */
type AgentId = AgentId.T
object AgentId extends RefinedType[String, Not[Blank]] {
  given CanEqual[T, T] = CanEqual.derived
}

/** The AS's local name for one WIP registration. */
type RegistrationId = RegistrationId.T
object RegistrationId extends RefinedType[String, Not[Blank]] {
  given CanEqual[T, T] = CanEqual.derived
}

/** The name of a JWT claim. */
type ClaimName = ClaimName.T
object ClaimName extends RefinedType[String, Not[Blank]] {
  given CanEqual[T, T] = CanEqual.derived
}

/** A claim name that authorization policy may read. `nickname` is excluded by the type: it
  * MUST NOT be used in authorization decisions (section 10).
  */
type PolicyClaim = PolicyClaim.T
object PolicyClaim
    extends RefinedType[
      String,
      Not[Blank] & DescribedAs[Not[StrictEqual["nickname"]], "nickname MUST NOT be used for authorization"]
    ] {
  given CanEqual[T, T] = CanEqual.derived
}

/** Display name of an Agent. Issuers SHOULD keep it to 64 characters (section 5.1). */
type Nickname = Nickname.T
object Nickname extends RefinedType[String, MaxLength[64]] {
  given CanEqual[T, T] = CanEqual.derived

  /** Recipients MAY truncate an over-long nickname. */
  def truncate(value: String): Nickname = assume(value.take(64))
}

/** One OAuth scope token: `1*( %x21 / %x23-5B / %x5D-7E )` (RFC 6749 section 3.3). */
type ScopeToken = ScopeToken.T
object ScopeToken extends RefinedType[String, Match["[\\x21\\x23-\\x5B\\x5D-\\x7E]+"]] {
  given CanEqual[T, T] = CanEqual.derived

  /** A space-separated scope string. */
  def parse(scope: String): Either[String, Set[ScopeToken]] =
    scope.split(' ').iterator.filter(_.nonEmpty).toList.traverseEither(either).map(_.toSet)

  def render(scopes: Set[ScopeToken]): String =
    scopes.toList.map(s => s.value: String).sorted.mkString(" ")

  extension [A](as: List[A]) {
    private def traverseEither[B](f: A => Either[String, B]): Either[String, List[B]] =
      as.foldRight[Either[String, List[B]]](Right(Nil)) { (a, acc) =>
        for { b <- f(a); bs <- acc } yield b :: bs
      }
  }
}

/** How many new Agents a registration accepts on first assertion (section 10). */
type AgentLimit = AgentLimit.T
object AgentLimit extends RefinedType[Int, Positive] {
  given CanEqual[T, T] = CanEqual.derived
}

/** A positive byte count. */
type ByteLimit = ByteLimit.T
object ByteLimit extends RefinedType[Int, Positive] {
  given CanEqual[T, T] = CanEqual.derived
}
