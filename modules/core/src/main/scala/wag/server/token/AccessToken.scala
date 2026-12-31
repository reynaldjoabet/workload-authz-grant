package wag.server.token

import io.github.iltotore.iron.*
import io.github.iltotore.iron.constraint.all.*

import wag.model.{Scope, TextCredential, TextCredentialCompanion, VisibleAscii}

/** A bearer access token (RFC 6749 appendix A.12: non-blank printable ASCII). Its issuer chooses the format. See
  * [[wag.model.Assertion]] for why it is wrapped.
  */
final class AccessToken private (value: String :| (Not[Blank] & VisibleAscii))
    extends TextCredential[Not[Blank] & VisibleAscii](value)
object AccessToken extends TextCredentialCompanion[AccessToken, Not[Blank] & VisibleAscii](new AccessToken(_))

final case class IssuedAccessToken(token: AccessToken, expiresInSeconds: Long, scope: Set[Scope])
