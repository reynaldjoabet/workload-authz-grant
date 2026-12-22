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

  /** An https URL with a host and no fragment. */
  inline def https(inline value: String): Boolean = ${ httpsCode('value) }

  /** The same, and no query. */
  inline def httpsWithoutQuery(inline value: String): Boolean = ${ httpsWithoutQueryCode('value) }

  /** An absolute URI without a fragment. */
  inline def absolute(inline value: String): Boolean = ${ absoluteCode('value) }

  def isHttps(value: String): Boolean = parse(value).exists(https)

  def isHttpsWithoutQuery(value: String): Boolean = parse(value).exists(u => https(u) && u.getRawQuery == null)

  def isAbsolute(value: String): Boolean = parse(value).exists(u => u.isAbsolute && u.getRawFragment == null)

  private def parse(value: String): Option[URI] = Try(URI(value)).toOption

  private def https(u: URI): Boolean =
    "https".equals(u.getScheme) && u.getHost != null && u.getHost.nonEmpty && u.getRawFragment == null

  private def httpsCode(value: Expr[String])(using Quotes): Expr[Boolean] =
    value.value.fold('{ isHttps($value) })(v => Expr(isHttps(v)))

  private def httpsWithoutQueryCode(value: Expr[String])(using Quotes): Expr[Boolean] =
    value.value.fold('{ isHttpsWithoutQuery($value) })(v => Expr(isHttpsWithoutQuery(v)))

  private def absoluteCode(value: Expr[String])(using Quotes): Expr[Boolean] =
    value.value.fold('{ isAbsolute($value) })(v => Expr(isAbsolute(v)))
}
