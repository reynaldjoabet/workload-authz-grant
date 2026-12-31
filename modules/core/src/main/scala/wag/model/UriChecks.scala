package wag.model

import java.net.URI
import scala.quoted.*
import scala.util.Try

/** The URI rules behind [[HttpsUrl]], [[IssuerId]] and [[ResourceUri]].
  *
  * Iron cannot run `java.net.URI` while compiling, so the inline methods are macros that do: a literal is checked by
  * the compiler, and `HttpsUrl("https://...")` works like any other refined literal. Any other value is checked by the
  * same code at run time. In a file of its own, because a macro must be compiled before the code that uses it.
  *
  * Public only because the macros expand in the code that calls them.
  */
object UriChecks {

  /** An https URL with a host and no fragment: the rule of [[HttpsUrl]]. */
  inline def checkHttpsUrl(inline value: String): Boolean = ${ httpsUrlCode('value) }

  /** The same, and no query: the rule of [[IssuerId]]. */
  inline def checkIssuerUrl(inline value: String): Boolean = ${ issuerUrlCode('value) }

  /** An absolute URI without a fragment: the rule of [[ResourceUri]]. */
  inline def checkResourceUri(inline value: String): Boolean = ${ resourceUriCode('value) }

  def isHttpsUrl(value: String): Boolean = parse(value).exists(hasHttpsAndHost)

  def isIssuerUrl(value: String): Boolean = parse(value).exists(u => hasHttpsAndHost(u) && u.getRawQuery == null)

  def isResourceUri(value: String): Boolean = parse(value).exists(u => u.isAbsolute && u.getRawFragment == null)

  private def parse(value: String): Option[URI] = Try(URI(value)).toOption

  /** https, a host, no user name or password (RFC 9110 section 4.2.4), a port if any between 1 and 65535, and no
    * fragment.
    */
  private def hasHttpsAndHost(u: URI): Boolean =
    "https".equals(u.getScheme) && u.getHost != null && u.getHost.nonEmpty && u.getRawUserInfo == null &&
      (u.getPort == -1 || (u.getPort >= 1 && u.getPort <= 65535)) && u.getRawFragment == null

  private def httpsUrlCode(value: Expr[String])(using Quotes): Expr[Boolean] =
    value.value.fold('{ isHttpsUrl($value) })(v => Expr(isHttpsUrl(v)))

  private def issuerUrlCode(value: Expr[String])(using Quotes): Expr[Boolean] =
    value.value.fold('{ isIssuerUrl($value) })(v => Expr(isIssuerUrl(v)))

  private def resourceUriCode(value: Expr[String])(using Quotes): Expr[Boolean] =
    value.value.fold('{ isResourceUri($value) })(v => Expr(isResourceUri(v)))
}
