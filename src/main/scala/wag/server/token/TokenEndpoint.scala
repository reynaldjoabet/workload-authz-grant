package wag.server.token

import cats.data.EitherT
import cats.effect.Sync
import cats.syntax.all.*

import wag.Wag
import wag.model.*
import wag.server.AuthorizationServerConfig
import wag.server.agent.AgentDirectory
import wag.server.policy.GrantPolicy
import wag.server.registration.{WipKeyResolver, WipRegistrations}
import wag.server.validation.{ReplayGuard, ValidatedWag, WagValidator}

/** A successful token response. There is no refresh token: the AS MUST NOT issue one for this grant (section 5).
  */
final case class TokenResponse(accessToken: String, expiresIn: Long, scope: Set[ScopeToken]) {
  val tokenType: String = "Bearer"
}

/** Handles `grant_type=urn:ietf:params:oauth:grant-type:jwt-bearer` token requests that carry a WAG (section 5).
  *
  * No client authentication is required and `client_id` has no meaning here: the AS MUST NOT require a client
  * registration per Agent.
  */
final class TokenEndpoint[F[_]: Sync](
    config: AuthorizationServerConfig,
    validator: WagValidator[F],
    policy: GrantPolicy[F],
    tokens: AccessTokenIssuer[F]
) {

  private type Result[A] = EitherT[F, OAuthError, A]

  /** @param form
    *   the decoded application/x-www-form-urlencoded body, every value of every parameter
    */
  def handle(form: Map[String, List[String]]): F[Either[OAuthError, TokenResponse]] = {
    val flow: Result[TokenResponse] = for {
      grantType <- EitherT.fromEither[F](required(form, "grant_type"))
      _         <- EitherT.fromEither[F](
        Either.cond(
          grantType == Wag.GrantType,
          (),
          OAuthError.unsupportedGrantType(s"unsupported grant_type $grantType")
        )
      )
      assertion <- EitherT.fromEither[F](required(form, "assertion"))
      resource  <- EitherT.fromEither[F](resourceOf(form))
      scopeArg  <- EitherT.fromEither[F](optional(form, "scope"))
      narrowed  <- EitherT.fromEither[F](
        scopeArg.traverse(ScopeToken.parse).leftMap(e => OAuthError("invalid_scope", s"malformed scope: $e"))
      )
      wag       <- EitherT(validator.validate(assertion)).leftMap(OAuthError.fromWag(_, config.errorUri))
      requested <- EitherT.fromEither[F](requestedScope(wag, narrowed))
      grant     <- EitherT(policy.decide(wag, resource, requested))
        .leftMap(OAuthError.fromPolicy(_, wag.agent, config.errorUri))
      token <- EitherT.liftF(tokens.issue(wag, grant))
    } yield TokenResponse(token.value, token.expiresInSeconds, token.scope)
    flow.value
  }

  /** The WIP asserts scopes in the `scope` claim. A `scope` request parameter (RFC 7523 section 2.1) may only narrow
    * them further.
    */
  private def requestedScope(
      wag: ValidatedWag,
      narrowed: Option[Set[ScopeToken]]
  ): Either[OAuthError, Set[ScopeToken]] =
    (wag.claims.scope, narrowed) match {
      case (asserted, None)                        => Right(asserted)
      case (asserted, Some(n)) if asserted.isEmpty => Right(n)
      case (asserted, Some(n))                     =>
        val both = asserted.intersect(n)
        Either.cond(
          both.nonEmpty,
          both,
          OAuthError("invalid_scope", "requested scope is outside the assertion's scope")
        )
    }

  /** `resource` is RECOMMENDED; the AS MAY refuse a request that lacks it (RFC 8707). */
  private def resourceOf(form: Map[String, List[String]]): Either[OAuthError, Option[ResourceUri]] =
    form.getOrElse("resource", Nil) match {
      case Nil if config.requireResource => Left(OAuthError("invalid_target", "the resource parameter is required"))
      case Nil                           => Right(None)
      case r :: Nil                      =>
        ResourceUri.either(r).bimap(e => OAuthError("invalid_target", s"resource: $e"), Some(_))
      case _ => Left(OAuthError("invalid_target", "only one resource per request is supported"))
    }

  // RFC 6749 section 3.2: request parameters MUST NOT be included more than once.
  private def optional(form: Map[String, List[String]], name: String): Either[OAuthError, Option[String]] =
    form.getOrElse(name, Nil) match {
      case Nil      => Right(None)
      case v :: Nil => Right(Some(v))
      case _        => Left(OAuthError.invalidRequest(s"$name appears more than once"))
    }

  private def required(form: Map[String, List[String]], name: String): Either[OAuthError, String] =
    optional(form, name).flatMap(_.filter(_.nonEmpty).toRight(OAuthError.invalidRequest(s"$name is missing")))
}

object TokenEndpoint {

  /** Wires an endpoint with in-memory replay protection and Agent tracking. */
  def inMemory[F[_]: Sync](
      config: AuthorizationServerConfig,
      registrations: WipRegistrations,
      keys: WipKeyResolver[F],
      policy: GrantPolicy[F],
      tokens: AccessTokenIssuer[F]
  ): F[TokenEndpoint[F]] =
    for {
      replay <- ReplayGuard.inMemory[F]
      agents <- AgentDirectory.inMemory[F]
    } yield new TokenEndpoint[F](
      config,
      new WagValidator[F](config, registrations, keys, replay, agents),
      policy,
      tokens
    )
}
