package wag.server.validation

import com.nimbusds.jose.crypto.{ECDSAVerifier, RSASSAVerifier}
import com.nimbusds.jose.jwk.{ECKey, JWK, JWKMatcher, JWKSelector, RSAKey}
import com.nimbusds.jose.{JWSHeader, JWSVerifier}
import com.nimbusds.jwt.{JWTClaimsSet, SignedJWT}
import java.time.Instant
import java.util.Locale
import scala.jdk.CollectionConverters.*
import scala.util.Try

import wag.Wag
import wag.model.*
import wag.server.AuthorizationServerConfig
import wag.server.registration.{WipRegistration, WipRegistrations}

/** A WAG that names a trusted WIP and has an acceptable header. Its signature is not checked yet, so nothing in it can
  * be believed.
  */
private[wag] final case class UnverifiedWag(jwt: SignedJWT, claims: JWTClaimsSet, registration: WipRegistration)

/** The outcome of checking a signature against one set of keys. */
private[wag] enum SignatureCheck derives CanEqual {
  case Valid
  case Invalid

  /** No key fits the header. The WIP may have rotated its keys, so fetch them again. */
  case NoMatchingKey
}

/** The checks an AS must make on a WAG (section 5.1 and section 6.1), for the `WagValidator` of each effect library.
  * The validator fetches the keys and keeps the state; every decision is made here.
  *
  * Order of use: [[beforeSignature]], [[checkSignature]], [[checkClaims]], then single use of the `jti`.
  */
private[wag] final class WagChecks(config: AuthorizationServerConfig, registrations: WipRegistrations) {

  /** Everything that can be checked without the WIP's keys. */
  def beforeSignature(assertion: Assertion): Either[WagError, UnverifiedWag] =
    for {
      jwt    <- parse(assertion)
      claims <- claimsOf(jwt)
      reg    <- matchRegistration(claims)
      _      <- checkType(jwt.getHeader)
      _      <- checkAlgorithm(jwt.getHeader)
    } yield UnverifiedWag(jwt, claims, reg)

  /** @param keys
    *   keys of the matched registration's issuer, and of no other (section 6.1)
    */
  def checkSignature(wag: UnverifiedWag, keys: VerificationKeys): SignatureCheck = {
    val candidates = candidateKeys(wag.jwt.getHeader, keys)
    if (candidates.isEmpty) SignatureCheck.NoMatchingKey
    else if (candidates.exists(k => verifier(k).exists(v => Try(wag.jwt.verify(v)).getOrElse(false))))
      SignatureCheck.Valid
    else SignatureCheck.Invalid
  }

  /** When a WAG stops being accepted. The replay check must remember it for exactly as long. */
  def acceptedUntil(claims: WagClaims): Instant = acceptedUntil(claims.expiresAt)

  /** Section 5.1 claims, plus the RFC 7519 time checks. */
  def checkClaims(wag: UnverifiedWag, now: Instant): Either[WagError, WagClaims] = {
    val c                                 = wag.claims
    val skew                              = config.clockSkew.toMillis
    def invalid(reason: String): WagError = WagError.InvalidClaims(reason)

    for {
      sub <- AgentId.either(Option(c.getSubject).getOrElse("")).left.map(_ => invalid("sub is missing"))
      aud <- Option(c.getAudience).map(_.asScala.toList).getOrElse(Nil) match {
        case single :: Nil => Right(single)
        case Nil           => Left(invalid("aud is missing"))
        case _             => Left(invalid("aud must be a single value"))
      }
      _   <- Either.cond(acceptsAudience(aud), (), invalid(s"aud $aud is not this authorization server"))
      exp <- Option(c.getExpirationTime).map(_.toInstant).toRight(invalid("exp is missing"))
      iat <- Option(c.getIssueTime).map(_.toInstant).toRight(invalid("iat is missing"))
      _   <- Either.cond(now.isBefore(acceptedUntil(exp)), (), WagError.Expired)
      _   <- Either.cond(!iat.isAfter(now.plusMillis(skew)), (), invalid("iat is in the future"))
      _   <- Either.cond(exp.isAfter(iat), (), invalid("exp is not after iat"))
      _   <- Either.cond(
        !exp.isAfter(iat.plusMillis(config.maxAssertionLifetime.toMillis)),
        (),
        invalid(s"assertion lifetime exceeds ${config.maxAssertionLifetime}")
      )
      _ <- Option(c.getNotBeforeTime).map(_.toInstant) match {
        case Some(nbf) if nbf.isAfter(now.plusMillis(skew)) => Left(invalid("nbf is in the future"))
        case _                                              => Right(())
      }
      jti      <- JwtId.either(Option(c.getJWTID).getOrElse("")).left.map(_ => invalid("jti is missing"))
      scopeStr <- stringClaim(c, "scope")
      scope    <- scopeStr match {
        case None    => Right(None)
        case Some(s) => Scope.parse(s).map(Some(_)).left.map(e => invalid(s"scope: $e"))
      }
      nickname <- stringClaim(c, "nickname").map(_.map(Nickname.truncate))
    } yield WagClaims(wag.registration.issuer, sub, aud, exp, iat, jti, scope, nickname, c)
  }

  private def parse(assertion: Assertion): Either[WagError, SignedJWT] =
    if (assertion.value.length > config.maxAssertionBytes) Left(WagError.Malformed("assertion too large"))
    else
      Try(SignedJWT.parse(assertion.value)).toEither.left.map(e =>
        WagError.Malformed(s"not a signed JWT: ${e.getMessage}")
      )

  private def claimsOf(jwt: SignedJWT): Either[WagError, JWTClaimsSet] =
    Try(jwt.getJWTClaimsSet).toEither.left.map(e => WagError.Malformed(s"bad claims set: ${e.getMessage}"))

  /** Section 6.1: `iss` (and the differentiating claim, if registered) select exactly one registration. */
  private def matchRegistration(claims: JWTClaimsSet): Either[WagError, WipRegistration] = {
    val iss = Option(claims.getIssuer).getOrElse("")
    registrations.matching(claims) match {
      case reg :: Nil => Right(reg)
      case Nil        => Left(WagError.UntrustedIssuer(iss))
      case _          => Left(WagError.AmbiguousRegistration(iss)) // ruled out by WipRegistrations.of
    }
  }

  /** `typ` compared as in RFC 7515 section 4.1.9: case-insensitive, "application/" optional. */
  private def checkType(header: JWSHeader): Either[WagError, Unit] = {
    val found = Option(header.getType).map(_.getType)
    val ok    = found.exists { t =>
      val lower = t.toLowerCase(Locale.ROOT)
      val full  = if (lower.contains("/")) lower else s"application/$lower"
      full == s"application/${Wag.JwtType}"
    }
    Either.cond(ok, (), WagError.WrongType(found))
  }

  private def checkAlgorithm(header: JWSHeader): Either[WagError, Unit] =
    Either.cond(
      config.allowedAlgorithms.contains(header.getAlgorithm),
      (),
      WagError.DisallowedAlgorithm(header.getAlgorithm.getName)
    )

  /** Keys selected by the header's `alg`, `kid` and the like. The selector only filters the registered set; it never
    * fetches or trusts key material named in the header.
    */
  private def candidateKeys(header: JWSHeader, set: VerificationKeys): List[JWK] =
    Option(JWKMatcher.forJWSHeader(header)) match {
      case None          => Nil
      case Some(matcher) => JWKSelector(matcher).select(set).asScala.toList
    }

  private def verifier(key: JWK): Option[JWSVerifier] =
    key match {
      case k: ECKey  => Try(ECDSAVerifier(k.toPublicJWK)).toOption
      case k: RSAKey => Try(RSASSAVerifier(k.toPublicJWK)).toOption
      case _         => None
    }

  private def acceptedUntil(exp: Instant): Instant = exp.plusMillis(config.clockSkew.toMillis)

  private def acceptsAudience(aud: String): Boolean =
    aud == config.issuer || (config.acceptTokenEndpointAsAudience && aud == config.tokenEndpoint)

  private def stringClaim(c: JWTClaimsSet, name: String): Either[WagError, Option[String]] =
    Try(Option(c.getStringClaim(name))).toEither.left.map(_ => WagError.InvalidClaims(s"$name must be a string"))
}
