package wag.server.validation

/** A WAG whose signature was checked with a key of its registration. Its claims are not checked yet.
  *
  * A type of its own, so that the claims of a WAG with an unchecked signature cannot be accepted by mistake.
  */
private[wag] final case class SignatureVerifiedWag(wag: UnverifiedWag)
