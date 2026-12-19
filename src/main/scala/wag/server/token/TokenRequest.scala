package wag.server.token

import cats.syntax.all.*

import wag.Wag
import wag.model.*
import wag.server.validation.WagError

/** A token request that presents a WAG (section 5).
  *
  * @param assertion
  *   the WAG, not checked yet
  * @param resource
  *   the target resource (RFC 8707). RECOMMENDED by the draft, so an AS may insist on it.
  * @param scope
  *   the `scope` request parameter (RFC 7523 section 2.1), if it was sent
  */
final case class TokenRequest(
    assertion: Assertion,
    resource: Option[ResourceUri] = None,
    scope: Option[Set[ScopeToken]] = None
) derives CanEqual {

  /** The assertion is a bearer credential, so it is kept out of logs. */
  override def toString: String = s"TokenRequest([redacted], $resource, $scope)"
}

object TokenRequest {

  /** @param form
    *   the decoded application/x-www-form-urlencoded body, every value of every parameter. Unknown parameters are
    *   ignored, including `client_id`, which has no meaning here.
    */
  def fromForm(form: Map[String, List[String]]): Either[OAuthError, TokenRequest] =
    for {
      grantType <- required(form, "grant_type")
      _         <- Either.cond(
        grantType == Wag.GrantType,
        (),
        OAuthError.unsupportedGrantType(s"unsupported grant_type $grantType")
      )
      raw       <- required(form, "assertion")
      assertion <- Assertion.either(raw).leftMap(e => OAuthError.fromWag(WagError.Malformed(e), None))
      resource  <- resourceOf(form)
      scopeArg  <- optional(form, "scope")
      scope     <- scopeArg
        .traverse(ScopeToken.parse)
        .leftMap(e => OAuthError(OAuthErrorCode.InvalidScope, s"malformed scope: $e"))
    } yield TokenRequest(assertion, resource, scope)

  private def resourceOf(form: Map[String, List[String]]): Either[OAuthError, Option[ResourceUri]] =
    form.getOrElse("resource", Nil) match {
      case Nil      => Right(None)
      case r :: Nil =>
        ResourceUri.either(r).bimap(e => OAuthError(OAuthErrorCode.InvalidTarget, s"resource: $e"), Some(_))
      case _ => Left(OAuthError(OAuthErrorCode.InvalidTarget, "only one resource per request is supported"))
    }

  // RFC 6749 section 3.2: request parameters MUST NOT be included more than once, and one without a value counts as
  // omitted.
  private def optional(form: Map[String, List[String]], name: String): Either[OAuthError, Option[String]] =
    form.getOrElse(name, Nil) match {
      case Nil      => Right(None)
      case v :: Nil => Right(Some(v).filter(_.nonEmpty))
      case _        => Left(OAuthError.invalidRequest(s"$name appears more than once"))
    }

  private def required(form: Map[String, List[String]], name: String): Either[OAuthError, String] =
    optional(form, name).flatMap(_.toRight(OAuthError.invalidRequest(s"$name is missing")))
}
