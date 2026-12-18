package wag.model

import io.github.iltotore.iron.*
import java.net.URI
import scala.util.Try

/** An https URL with a host and no fragment. */
final class HttpsUrlConstraint

object HttpsUrlConstraint {
  given Constraint[String, HttpsUrlConstraint] with {
    override inline def test(inline value: String): Boolean = UriChecks.https(value, allowQuery = true)
    override inline def message: String                     = "Should be an https URL with a host and no fragment"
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
    override inline def message: String                     = "Should be an absolute URI without a fragment"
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
