package wag.server.token

import wag.model.{ConstantTimeEquality, Scope}

/** An access token; [[value]] is the token itself. A bearer credential, so it is a small final class that hides its
  * value, for the reasons given on [[wag.model.Assertion]].
  */
final class AccessToken(val value: String) {
  override def toString: String = "AccessToken([redacted])"

  override def equals(other: Any): Boolean = other match {
    case that: AccessToken => ConstantTimeEquality.areEqual(value, that.value)
    case _                 => false
  }

  override def hashCode: Int = value.hashCode
}

object AccessToken {
  given CanEqual[AccessToken, AccessToken] = CanEqual.derived
}

final case class IssuedAccessToken(token: AccessToken, expiresInSeconds: Long, scope: Set[Scope])
