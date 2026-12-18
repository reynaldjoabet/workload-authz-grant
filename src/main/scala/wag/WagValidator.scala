package wag

import cats.data.EitherT
import cats.effect.{Clock, Sync}
import cats.syntax.all.*
import com.nimbusds.jose.{JWSHeader, JWSVerifier}
import com.nimbusds.jose.crypto.{ECDSAVerifier, RSASSAVerifier}
import com.nimbusds.jose.jwk.{ECKey, JWK, JWKMatcher, JWKSelector, JWKSet, RSAKey}
import com.nimbusds.jwt.{JWTClaimsSet, SignedJWT}

import java.time.Instant
import java.util.Locale
import scala.jdk.CollectionConverters.*
import scala.util.Try

/** The checked contents of a WAG. */
final case class WagClaims(
    issuer: IssuerId,
    subject: AgentId,
    audience: String,
    expiresAt: Instant,
    issuedAt: Instant,
    jwtId: String,
    scope: Set[ScopeToken],
    nickname: Option[Nickname],
    private val raw: JWTClaimsSet
) {

  /** A claim for authorization policy. [[PolicyClaim]] cannot name `nickname`, which MUST NOT
    * be used in authorization decisions (section 10).
    */
  def policyClaim(name: PolicyClaim): Option[AnyRef] = Option(raw.getClaim(name.value))

  /** A string or string-array claim as a set, e.g. `roles`. */
  def stringValues(name: PolicyClaim): Set[String] =
    policyClaim(name) match {
      case Some(s: String)                 => Set(s)
      case Some(values: java.util.List[?]) => values.asScala.collect { case s: String => s }.toSet
      case _                               => Set.empty
    }
}

/** A WAG that passed every check, with the registration it matched. */
final case class ValidatedWag(registration: WipRegistration, agent: AgentKey, claims: WagClaims)

/** Checks a WAG the way an AS must (section 5.1 and section 6.1). */
final class WagValidator[F[_]: Sync](
    config: AsConfig,
    registrations: Registrations,
    keys: KeyResolver[F],
    replay: ReplayGuard[F],
    agents: AgentDirectory[F]
) {

  private type Result[A] = EitherT[F, WagError, A]

  def validate(assertion: String): F[Either[WagError, ValidatedWag]] = {
    val checks: Result[ValidatedWag] = for {
      now    <- EitherT.liftF(Clock[F].realTimeInstant)
      jwt    <- EitherT.fromEither[F](parse(assertion))
      raw    <- EitherT.fromEither[F](claimsOf(jwt))
      reg    <- EitherT.fromEither[F](matchRegistration(raw))
      _      <- EitherT.fromEither[F](checkType(jwt.getHeader))
      _      <- EitherT.fromEither[F](checkAlgorithm(jwt.getHeader))
      _      <- verifySignature(jwt, reg)
      claims <- EitherT.fromEither[F](checkClaims(reg, raw, now))
      _ <- EitherT(replay.firstUse(reg.id, claims.jwtId, claims.expiresAt, now).map { fresh =>
        Either.cond(fresh, (), WagError.Replayed)
      })
      record <- EitherT(agents.observe(reg, claims.subject, claims.nickname, now))
    } yield ValidatedWag(reg, record.key, claims)
    checks.value
  }

  private def parse(assertion: String): Either[WagError, SignedJWT] =
    if (assertion.length > config.maxAssertionBytes.value) Left(WagError.Malformed("assertion too large"))
    else
      Try(SignedJWT.parse(assertion)).toEither.leftMap(e => WagError.Malformed(s"not a signed JWT: ${e.getMessage}"))

  private def claimsOf(jwt: SignedJWT): Either[WagError, JWTClaimsSet] =
    Try(jwt.getJWTClaimsSet).toEither.leftMap(e => WagError.Malformed(s"bad claims set: ${e.getMessage}"))

  /** Section 6.1: `iss` (and the tenant claim, if registered) select exactly one registration. */
  private def matchRegistration(claims: JWTClaimsSet): Either[WagError, WipRegistration] = {
    val iss = Option(claims.getIssuer).getOrElse("")
    registrations.matching(claims) match {
      case reg :: Nil => Right(reg)
      case Nil        => Left(WagError.UntrustedIssuer(iss))
      case _          => Left(WagError.AmbiguousRegistration(iss)) // ruled out by Registrations.of
    }
  }

  /** `typ` compared as in RFC 7515 section 4.1.9: case-insensitive, "application/" optional. */
  private def checkType(header: JWSHeader): Either[WagError, Unit] = {
    val found = Option(header.getType).map(_.getType)
    val ok = found.exists { t =>
      val lower = t.toLowerCase(Locale.ROOT)
      val full  = if (lower.contains("/")) lower else s"application/$lower"
      full == s"application/${Wag.MediaType}"
    }
    Either.cond(ok, (), WagError.WrongType(found))
  }

  private def checkAlgorithm(header: JWSHeader): Either[WagError, Unit] =
    Either.cond(
      config.allowedAlgorithms.contains(header.getAlgorithm),
      (),
      WagError.DisallowedAlgorithm(header.getAlgorithm.getName)
    )

  /** Only keys of the matched registration's issuer are used (section 6.1). If no key matches,
    * the WIP may have rotated keys: refresh once and try again.
    */
  private def verifySignature(jwt: SignedJWT, reg: WipRegistration): Result[Unit] = {
    def attempt(set: JWKSet): Option[Either[WagError, Unit]] = {
      val candidates = candidateKeys(jwt.getHeader, set)
      if (candidates.isEmpty) None
      else if (candidates.exists(k => verifier(k).exists(v => Try(jwt.verify(v)).getOrElse(false))))
        Some(Right(()))
      else Some(Left(WagError.BadSignature))
    }

    EitherT(keys.keysFor(reg)).leftMap(WagError.KeysUnavailable(_)).flatMap { set =>
      attempt(set) match {
        case Some(result) => EitherT.fromEither[F](result)
        case None =>
          EitherT(keys.refresh(reg)).leftMap(WagError.KeysUnavailable(_)).flatMap { fresh =>
            EitherT.fromEither[F](attempt(fresh).getOrElse(Left(WagError.NoMatchingKey)))
          }
      }
    }
  }

  /** Keys selected by the header's `alg`, `kid` and the like. The selector only filters the
    * registered set; it never fetches or trusts key material named in the header.
    */
  private def candidateKeys(header: JWSHeader, set: JWKSet): List[JWK] =
    Option(JWKMatcher.forJWSHeader(header)) match {
      case None          => Nil
      case Some(matcher) => new JWKSelector(matcher).select(set).asScala.toList
    }

  private def verifier(key: JWK): Option[JWSVerifier] =
    key match {
      case k: ECKey  => Try(new ECDSAVerifier(k.toPublicJWK)).toOption
      case k: RSAKey => Try(new RSASSAVerifier(k.toPublicJWK)).toOption
      case _         => None
    }

  /** Section 5.1 claims, plus the RFC 7519 time checks. */
  private def checkClaims(
      reg: WipRegistration,
      c: JWTClaimsSet,
      now: Instant
  ): Either[WagError, WagClaims] = {
    val skew = config.clockSkew.toMillis
    def invalid(reason: String) = WagError.InvalidClaims(reason)

    for {
      sub <- AgentId.either(Option(c.getSubject).getOrElse("")).leftMap(_ => invalid("sub is missing"))
      aud <- Option(c.getAudience).map(_.asScala.toList).getOrElse(Nil) match {
        case single :: Nil => Right(single)
        case Nil           => Left(invalid("aud is missing"))
        case _             => Left(invalid("aud must be a single value"))
      }
      _   <- Either.cond(acceptsAudience(aud), (), invalid(s"aud $aud is not this authorization server"))
      exp <- Option(c.getExpirationTime).map(_.toInstant).toRight(invalid("exp is missing"))
      iat <- Option(c.getIssueTime).map(_.toInstant).toRight(invalid("iat is missing"))
      _   <- Either.cond(now.isBefore(exp.plusMillis(skew)), (), WagError.Expired)
      _   <- Either.cond(!iat.isAfter(now.plusMillis(skew)), (), invalid("iat is in the future"))
      _   <- Either.cond(exp.isAfter(iat), (), invalid("exp is not after iat"))
      _ <- Either.cond(
        !exp.isAfter(iat.plusMillis(config.maxAssertionLifetime.toMillis)),
        (),
        invalid(s"assertion lifetime exceeds ${config.maxAssertionLifetime}")
      )
      _ <- Option(c.getNotBeforeTime).map(_.toInstant) match {
        case Some(nbf) if nbf.isAfter(now.plusMillis(skew)) => Left(invalid("nbf is in the future"))
        case _                                             => Right(())
      }
      jti      <- Option(c.getJWTID).filter(_.nonEmpty).toRight(invalid("jti is missing"))
      scopeStr <- stringClaim(c, "scope")
      scope    <- scopeStr.traverse(ScopeToken.parse).leftMap(e => invalid(s"scope: $e"))
      nickname <- stringClaim(c, "nickname").map(_.map(Nickname.truncate))
    } yield WagClaims(reg.issuer, sub, aud, exp, iat, jti, scope.getOrElse(Set.empty), nickname, c)
  }

  private def acceptsAudience(aud: String): Boolean =
    aud == config.issuer.value || (config.acceptTokenEndpointAsAudience && aud == config.tokenEndpoint.value)

  private def stringClaim(c: JWTClaimsSet, name: String): Either[WagError, Option[String]] =
    Try(Option(c.getStringClaim(name))).toEither.leftMap(_ => WagError.InvalidClaims(s"$name must be a string"))
}
