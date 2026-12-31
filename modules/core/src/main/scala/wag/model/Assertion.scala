package wag.model

import io.github.iltotore.iron.*

/** A signed JWT in compact form (RFC 7515 section 7.1), three non-empty base64url parts: a WAG as a WIP issues it, and
  * the `assertion` parameter of a token request. Only the shape is checked here; whether to trust it is up to the
  * `WagValidator`.
  *
  * It is a bearer credential, so it is a small final class: a refined `String` prints its value, and a case class is a
  * `Product`, whose fields test and logging tools print whatever its `toString` says. [[value]] is the JWT itself, for
  * the code that sends or checks it.
  */
final class Assertion private (value: String :| CompactJws) extends TextCredential[CompactJws](value)
object Assertion extends TextCredentialCompanion[Assertion, CompactJws](new Assertion(_))
