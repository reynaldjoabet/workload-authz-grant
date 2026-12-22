package wag.model

/** A signed JWT in compact form (RFC 7515 section 7.1), three non-empty base64url parts: a WAG as a WIP issues it, and
  * the `assertion` parameter of a token request. Only the shape is checked here; whether to trust it is up to
  * [[wag.server.validation.WagValidator]].
  *
  * It is a bearer credential, so it is a small final class: a refined `String` prints its value, and a case class is a
  * `Product`, whose fields test and logging tools print whatever its `toString` says. [[value]] is the JWT itself, for
  * the code that sends or checks it.
  */
final class Assertion private (val value: String) {
  override def toString: String = "Assertion([redacted])"

  override def equals(other: Any): Boolean = other match {
    case that: Assertion => ConstantTimeEquality.areEqual(value, that.value)
    case _               => false
  }

  override def hashCode: Int = value.hashCode
}

object Assertion {
  given CanEqual[Assertion, Assertion] = CanEqual.derived

  private val CompactJws = "[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+".r

  /** For JWTs this library has just signed. */
  private[wag] def signed(compact: String): Assertion = Assertion(compact)

  def either(value: String): Either[String, Assertion] =
    Either.cond(CompactJws.matches(value), Assertion(value), "Should be a signed JWT in compact form")
}
