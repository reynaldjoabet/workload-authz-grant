package wag.model

import java.nio.charset.StandardCharsets.UTF_8
import java.security.MessageDigest

/** Compares credentials without showing, through the time it takes, how much of a guess was right. */
private[wag] object ConstantTimeEquality {
  def areEqual(a: String, b: String): Boolean = MessageDigest.isEqual(a.getBytes(UTF_8), b.getBytes(UTF_8))
}
