package wag.server.token

import wag.model.Scope
import wag.server.AuthorizationServerConfig
import wag.server.validation.WagClaims

/** The token endpoint's own rules, on top of the checks of the WAG and the policy. */
private[wag] object TokenRequestRules {

  /** `resource` is RECOMMENDED; the AS MAY refuse a request that lacks it (RFC 8707). */
  def checkResource(config: AuthorizationServerConfig, request: TokenRequest): Either[OAuthError, Unit] =
    Either.cond(
      !config.requireResource || request.resource.isDefined,
      (),
      OAuthError(OAuthErrorCode.InvalidTarget, "the resource parameter is required")
    )

  /** The WIP asserts scopes in the `scope` claim. A `scope` request parameter (RFC 7523 section 2.1) may only narrow
    * them further.
    */
  def requestedScope(wag: WagClaims, narrowed: Option[Set[Scope]]): Either[OAuthError, Option[Set[Scope]]] =
    (wag.scope, narrowed) match {
      case (asserted, None)          => Right(asserted)
      case (None, Some(n))           => Right(Some(n))
      case (Some(asserted), Some(n)) =>
        val both = asserted.intersect(n)
        Either.cond(
          both.nonEmpty,
          Some(both),
          OAuthError(OAuthErrorCode.InvalidScope, "requested scope is outside the assertion's scope")
        )
    }
}
