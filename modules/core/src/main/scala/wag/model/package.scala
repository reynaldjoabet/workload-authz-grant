package wag.model

import io.github.iltotore.iron.*
import io.github.iltotore.iron.constraint.all.*
import java.time.LocalDate
import java.util.UUID
import scala.concurrent.duration.FiniteDuration

// The types an OpenID Connect server needs besides those of the WAG draft, which are in RefinedTypes.scala. Top-level
// definitions, which replace the package object of Scala 2: `import wag.model.*` brings them in.
//
// A rule comes from the standard its comment names. A type whose comment names none has a rule of our own.
//
// A name that was already taken ends in 2: `ResourceUri2` (`ResourceUri` in RefinedTypes.scala) and `AccessToken2`
// (`wag.server.token.AccessToken`). No type here can be used as another, even one with the same rule.
//
// Credentials are classes that hide their value when printed, around a value iron has checked (Credential.scala).

// --- OAuth and OpenID Connect ---

/** A `client_id` (RFC 6749 appendix A.1). The RFC allows an empty one; we do not. */
type ClientId = ClientId.T
object ClientId extends RefinedSubtype[String, VisibleAscii] {
  given CanEqual[T, T] = CanEqual.derived
}

/** A `redirect_uri`: an absolute URI without a fragment (RFC 6749 section 3.1.2). Refusing the schemes that a browser
  * runs as code is our own rule.
  */
type RedirectUri = RedirectUri.T
object RedirectUri
    extends RefinedSubtype[
      String,
      ResourceUriConstraint &
        DescribedAs[Not[
          Match["(?i)(?:javascript|data|vbscript):.*"]
        ], "Should not be a javascript, data or vbscript URI"]
    ] {
  given CanEqual[T, T] = CanEqual.derived
}

/** The `state` of an authorization request (RFC 6749 appendix A.5). */
type State = State.T
object State extends RefinedSubtype[String, VisibleAscii] {
  given CanEqual[T, T] = CanEqual.derived
}

/** The `nonce` of an authentication request, repeated in the ID token (OpenID Connect Core section 2, which sets no
  * characters).
  */
type Nonce = Nonce.T
object Nonce extends RefinedSubtype[String, VisibleAscii] {
  given CanEqual[T, T] = CanEqual.derived
}

/** One scope (RFC 6749 section 3.3). The WAG code uses [[Scope]], which has the same rule. */
type ScopeToken = ScopeToken.T
object ScopeToken extends RefinedSubtype[String, ScopeText] {
  given CanEqual[T, T] = CanEqual.derived
}

/** The name of a claim. The WAG code uses [[ClaimName]], which has the same rule. */
type Claim = Claim.T
object Claim extends RefinedSubtype[String, Not[Blank]] {
  given CanEqual[T, T] = CanEqual.derived
}

/** A resource indicator (RFC 8707 section 2). The WAG code uses [[ResourceUri]], which has the same rule. */
type ResourceUri2 = ResourceUri2.T
object ResourceUri2 extends RefinedSubtype[String, ResourceUriConstraint] {
  given CanEqual[T, T] = CanEqual.derived
}

/** A PKCE `code_challenge` (RFC 7636 section 4.2). */
type CodeChallenge = CodeChallenge.T
object CodeChallenge extends RefinedSubtype[String, PkceText] {
  given CanEqual[T, T] = CanEqual.derived
}

/** An authentication context class (`acr`). It has no spaces, because `acr_values` is a list separated by them (OpenID
  * Connect Core section 3.1.2.1).
  */
type Acr = Acr.T
object Acr
    extends RefinedSubtype[String, DescribedAs[Match[
      "[\\x21-\\x7E]+"
    ], "Should be printable ASCII without spaces, and not empty"]] {
  given CanEqual[T, T] = CanEqual.derived
}

/** The `type` of an `authorization_details` entry (RFC 9396 section 2): a name or a URI. */
type AuthorizationDetailType = AuthorizationDetailType.T
object AuthorizationDetailType extends RefinedSubtype[String, VisibleAscii] {
  given CanEqual[T, T] = CanEqual.derived
}

/** An `error` code (RFC 6749 appendix A.7), from any server: specifications keep adding codes, so the list is open. The
  * codes our own token endpoint returns are the enum `wag.server.token.OAuthErrorCode`.
  */
type ErrorCode = ErrorCode.T
object ErrorCode
    extends RefinedSubtype[String, DescribedAs[Match[
      "[\\x20\\x21\\x23-\\x5B\\x5D-\\x7E]+"
    ], "Should be printable ASCII without quotes or backslashes, and not empty"]] {
  given CanEqual[T, T] = CanEqual.derived

  // RFC 6749 section 5.2
  val InvalidRequest: ErrorCode       = ErrorCode("invalid_request")
  val InvalidClient: ErrorCode        = ErrorCode("invalid_client")
  val InvalidGrant: ErrorCode         = ErrorCode("invalid_grant")
  val UnauthorizedClient: ErrorCode   = ErrorCode("unauthorized_client")
  val UnsupportedGrantType: ErrorCode = ErrorCode("unsupported_grant_type")
  val InvalidScope: ErrorCode         = ErrorCode("invalid_scope")
  // RFC 8707 section 2
  val InvalidTarget: ErrorCode = ErrorCode("invalid_target")
  // RFC 9396 section 5
  val InvalidAuthorizationDetails: ErrorCode = ErrorCode("invalid_authorization_details")
  // RFC 9449 sections 5 and 8
  val InvalidDpopProof: ErrorCode = ErrorCode("invalid_dpop_proof")
  val UseDpopNonce: ErrorCode     = ErrorCode("use_dpop_nonce")
}

/** The `jti` of an access token. A [[JwtId]] is the `jti` of a WAG. */
type AccessTokenId = AccessTokenId.T
object AccessTokenId extends RefinedSubtype[String, VisibleAscii] {
  given CanEqual[T, T] = CanEqual.derived
}

/** The `sid` claim. It appears in logout URLs, so it must be random and give access to nothing; [[SessionId]] is the
  * credential.
  */
type PublicSessionId = PublicSessionId.T
object PublicSessionId extends RefinedSubtype[String, Base64UrlText] {
  given CanEqual[T, T] = CanEqual.derived
}

/** Names all the refresh tokens that replaced one another. Random, and not made from a token. */
type RefreshTokenFamilyId = RefreshTokenFamilyId.T
object RefreshTokenFamilyId extends RefinedSubtype[String, Base64UrlText] {
  given CanEqual[T, T] = CanEqual.derived
}

/** Bytes as base64url text (RFC 7515 section 2). */
type Base64Url = Base64Url.T
object Base64Url extends RefinedSubtype[String, Base64UrlText] {
  given CanEqual[T, T] = CanEqual.derived
}

// --- Credentials ---

/** A `client_secret` (RFC 6749 appendix A.2). */
final class ClientSecret private (value: String :| VisibleAscii) extends TextCredential[VisibleAscii](value)
object ClientSecret extends TextCredentialCompanion[ClientSecret, VisibleAscii](new ClientSecret(_))

/** An authorization `code` (RFC 6749 appendix A.11). */
final class AuthorizationCode private (value: String :| VisibleAscii) extends TextCredential[VisibleAscii](value)
object AuthorizationCode extends TextCredentialCompanion[AuthorizationCode, VisibleAscii](new AuthorizationCode(_))

/** An authorization `code`, as an edge receives it. The same rule as [[AuthorizationCode]]. */
final class Code private (value: String :| VisibleAscii) extends TextCredential[VisibleAscii](value)
object Code extends TextCredentialCompanion[Code, VisibleAscii](new Code(_))

/** An authorization `code`, as a load test receives it. The same rule as [[AuthorizationCode]]. */
final class AuthCode private (value: String :| VisibleAscii) extends TextCredential[VisibleAscii](value)
object AuthCode extends TextCredentialCompanion[AuthCode, VisibleAscii](new AuthCode(_))

/** An access token from any server (RFC 6749 appendix A.12). The tokens our own token endpoint issues are
  * `wag.server.token.AccessToken` (`Not[Blank] & VisibleAscii`).
  */
final class AccessToken2 private (value: String :| VisibleAscii) extends TextCredential[VisibleAscii](value)
object AccessToken2 extends TextCredentialCompanion[AccessToken2, VisibleAscii](new AccessToken2(_))

/** A `refresh_token` (RFC 6749 appendix A.17). */
final class RefreshToken private (value: String :| VisibleAscii) extends TextCredential[VisibleAscii](value)
object RefreshToken extends TextCredentialCompanion[RefreshToken, VisibleAscii](new RefreshToken(_))

/** A signed ID token in compact form (RFC 7515 section 7.1). Only its shape is checked, not its signature. An encrypted
  * one has five parts and is refused.
  */
final class IdToken private (value: String :| CompactJws) extends TextCredential[CompactJws](value)
object IdToken extends TextCredentialCompanion[IdToken, CompactJws](new IdToken(_))

/** A PKCE `code_verifier` (RFC 7636 section 4.1). */
final class CodeVerifier private (value: String :| PkceText) extends TextCredential[PkceText](value)
object CodeVerifier extends TextCredentialCompanion[CodeVerifier, PkceText](new CodeVerifier(_))

/** The random part of a pushed authorization `request_uri` (RFC 9126 section 2.2). Base64url is our own choice. */
final class RequestUriReference private (value: String :| Base64UrlText) extends TextCredential[Base64UrlText](value)
object RequestUriReference
    extends TextCredentialCompanion[RequestUriReference, Base64UrlText](new RequestUriReference(_))

/** A password (RFC 6749 appendix A.16). How long it must be is up to the policy of the server. */
final class Password private (value: String :| OneLine) extends TextCredential[OneLine](value)
object Password extends TextCredentialCompanion[Password, OneLine](new Password(_))

/** A one-time code sent to, or generated by, the user. */
final class OtpCode private (value: String :| OneTimeDigits) extends TextCredential[OneTimeDigits](value)
object OtpCode extends TextCredentialCompanion[OtpCode, OneTimeDigits](new OtpCode(_))

/** A token against cross-site request forgery. */
final class Csrf private (value: String :| VisibleAscii) extends TextCredential[VisibleAscii](value)
object Csrf extends TextCredentialCompanion[Csrf, VisibleAscii](new Csrf(_))

/** The session, as the browser presents it (RFC 6265 section 4.1.1). */
final class SessionId private (value: String :| CookieValue) extends TextCredential[CookieValue](value)
object SessionId extends TextCredentialCompanion[SessionId, CookieValue](new SessionId(_))

/** The cookie of a login that is still going on (RFC 6265 section 4.1.1). */
final class ConversationCookie private (value: String :| CookieValue) extends TextCredential[CookieValue](value)
object ConversationCookie extends TextCredentialCompanion[ConversationCookie, CookieValue](new ConversationCookie(_))

/** The session cookie of an edge, the proxy in front of the APIs (RFC 6265 section 4.1.1). */
final class EdgeSession private (value: String :| CookieValue) extends TextCredential[CookieValue](value)
object EdgeSession extends TextCredentialCompanion[EdgeSession, CookieValue](new EdgeSession(_))

/** The single sign-on session cookie of the authorization server (RFC 6265 section 4.1.1). */
final class SsoSession private (value: String :| CookieValue) extends TextCredential[CookieValue](value)
object SsoSession extends TextCredentialCompanion[SsoSession, CookieValue](new SsoSession(_))

/** Secret bytes, such as a key: at least 128 bits. */
final class Secret private (value: IArray[Byte] :| MinLength[16]) extends ByteCredential[MinLength[16]](value)
object Secret extends ByteCredentialCompanion[Secret, MinLength[16]](new Secret(_)) {

  /** A secret of exactly 128 bits. */
  final class Bytes16 private[Secret] (value: IArray[Byte] :| FixedLength[16])
      extends ByteCredential[FixedLength[16]](value)
  object Bytes16 extends ByteCredentialCompanion[Bytes16, FixedLength[16]](new Bytes16(_))

  /** A secret of exactly 256 bits. */
  final class Bytes32 private[Secret] (value: IArray[Byte] :| FixedLength[32])
      extends ByteCredential[FixedLength[32]](value)
  object Bytes32 extends ByteCredentialCompanion[Bytes32, FixedLength[32]](new Bytes32(_))
}

/** Says that a refresh token was already exchanged for a new one. It has one value, so there is no rule to check. */
type RefreshAlreadyExchanged = RefreshAlreadyExchanged.T
object RefreshAlreadyExchanged extends RefinedSubtype[Unit, Pure] {
  given CanEqual[T, T] = CanEqual.derived

  def apply(): RefreshAlreadyExchanged = assume(())
}

// --- Results of cryptography ---

// They have no CanEqual, so `==` does not compile: on arrays it would compare the references. Compare them with
// `java.security.MessageDigest.isEqual`.

/** A hash, of 256 bits or more. */
type Digest = Digest.T
object Digest extends RefinedSubtype[IArray[Byte], MinLength[32]]

/** A message authentication code, of 128 bits or more. */
type MAC = MAC.T
object MAC extends RefinedSubtype[IArray[Byte], MinLength[16]]

/** The salt of a password hash, of 128 bits or more. */
type Salt = Salt.T
object Salt extends RefinedSubtype[IArray[Byte], MinLength[16]]

// --- Users ---

/** A user. */
type UserId = UserId.T
object UserId extends RefinedSubtype[UUID, UuidV7Constraint] {
  given CanEqual[T, T] = CanEqual.derived
}

/** One login, from its start to its end. A version 7 UUID shows when it was made, so it is not a credential. */
type AuthId = AuthId.T
object AuthId extends RefinedSubtype[UUID, UuidV7Constraint] {
  given CanEqual[T, T] = CanEqual.derived
}

/** A browser or an app a user signs in with. */
type UserAgentId = UserAgentId.T
object UserAgentId extends RefinedSubtype[UUID, UuidV7Constraint] {
  given CanEqual[T, T] = CanEqual.derived
}

/** A device of a user. */
type DeviceId = DeviceId.T
object DeviceId extends RefinedSubtype[UUID, UuidV7Constraint] {
  given CanEqual[T, T] = CanEqual.derived
}

/** The name a user signs in with (RFC 6749 appendix A.15 for the characters). */
type Login = Login.T
object Login extends RefinedSubtype[String, Not[Blank] & OneLine] {
  given CanEqual[T, T] = CanEqual.derived
}

/** An e-mail address. Only its shape is checked: whether it exists is known once a message to it was answered. The 254
  * characters are the longest path of RFC 5321 section 4.5.3.1.3 without its angle brackets.
  */
type Email = Email.T
object Email
    extends RefinedSubtype[
      String,
      MaxLength[254] &
        DescribedAs[Match[
          "[^\\s@\\p{Cntrl}]+@[^\\s@.\\p{Cntrl}]+(?:\\.[^\\s@.\\p{Cntrl}]+)+"
        ], "Should be an e-mail address"]
    ] {
  given CanEqual[T, T] = CanEqual.derived
}

/** A phone number as `+`, country code and number, 8 to 15 digits in all. Whether the number is in use, or possible in
  * its country, is not checked.
  */
type Phone = Phone.T
object Phone
    extends RefinedSubtype[String, DescribedAs[Match[
      "\\+[1-9][0-9]{7,14}"
    ], "Should be '+' and 8 to 15 digits, starting with the country code"]] {
  given CanEqual[T, T] = CanEqual.derived
}

/** The first name of a user. */
type FirstName = FirstName.T
object FirstName extends RefinedSubtype[String, PersonName] {
  given CanEqual[T, T] = CanEqual.derived
}

/** The last name of a user. */
type LastName = LastName.T
object LastName extends RefinedSubtype[String, PersonName] {
  given CanEqual[T, T] = CanEqual.derived
}

/** The middle name of a user. */
type MiddleName = MiddleName.T
object MiddleName extends RefinedSubtype[String, PersonName] {
  given CanEqual[T, T] = CanEqual.derived
}

/** The birth date of a user. That it is not in the future is for the code that has a clock to check. */
type BirthDate = BirthDate.T
object BirthDate extends RefinedSubtype[LocalDate, BirthDateConstraint] {
  given CanEqual[T, T] = CanEqual.derived
}

/** The id of a passkey, as base64url text. At most 1023 bytes (Web Authentication section 4), which are 1364
  * characters. It is public, unlike the private key it names.
  */
type CredentialId = CredentialId.T
object CredentialId extends RefinedSubtype[String, MaxLength[1364] & Base64UrlText] {
  given CanEqual[T, T] = CanEqual.derived
}

/** What a user calls a passkey. */
type PasskeyName = PasskeyName.T
object PasskeyName
    extends RefinedSubtype[String, DescribedAs[
      Trimmed & MinLength[1] & MaxLength[100] & OneLine,
      "Should be 1 to 100 characters on one line, without spaces around them"
    ]] {
  given CanEqual[T, T] = CanEqual.derived
}

/** The message that brings a one-time code, with `{{code}}` where the code goes. */
type OtpTemplate = OtpTemplate.T
object OtpTemplate extends RefinedSubtype[String, DescribedAs[Contain["{{code}}"], "Should contain {{code}}"]] {
  given CanEqual[T, T] = CanEqual.derived
}

// --- Configuration of the server ---

/** A tenant of the server. Not `wag.authlete.model.TenantId`, which Authlete chooses. */
type TenantId = TenantId.T
object TenantId extends RefinedSubtype[String, Slug] {
  given CanEqual[T, T] = CanEqual.derived
}

/** A resource server, by our own name for it. Its URI is a [[ResourceUri]]. */
type ResourceId = ResourceId.T
object ResourceId extends RefinedSubtype[String, Slug] {
  given CanEqual[T, T] = CanEqual.derived
}

/** A role. */
type RoleId = RoleId.T
object RoleId extends RefinedSubtype[String, Slug] {
  given CanEqual[T, T] = CanEqual.derived
}

/** An edge, the proxy in front of the APIs. */
type EdgeId = EdgeId.T
object EdgeId extends RefinedSubtype[String, Slug] {
  given CanEqual[T, T] = CanEqual.derived
}

/** A group of edges. */
type EdgeGroupId = EdgeGroupId.T
object EdgeGroupId extends RefinedSubtype[String, Slug] {
  given CanEqual[T, T] = CanEqual.derived
}

/** A partner organization. */
type PartnerId = PartnerId.T
object PartnerId extends RefinedSubtype[String, Slug] {
  given CanEqual[T, T] = CanEqual.derived
}

/** A saved set of authorization parameters. */
type PresetId = PresetId.T
object PresetId extends RefinedSubtype[String, Slug] {
  given CanEqual[T, T] = CanEqual.derived
}

/** A login form. */
type FormId = FormId.T
object FormId extends RefinedSubtype[String, Slug] {
  given CanEqual[T, T] = CanEqual.derived
}

/** A request that waits for approval. */
type ApprovalId = ApprovalId.T
object ApprovalId extends RefinedSubtype[String, VisibleAscii] {
  given CanEqual[T, T] = CanEqual.derived
}

/** A permission, such as `invoices:read`. */
type Permission = Permission.T
object Permission extends RefinedSubtype[String, PermissionText] {
  given CanEqual[T, T] = CanEqual.derived
}

/** A permission, as an edge knows it. The same rule as [[Permission]]. */
type PermissionId = PermissionId.T
object PermissionId extends RefinedSubtype[String, PermissionText] {
  given CanEqual[T, T] = CanEqual.derived
}

/** One endpoint of a resource server. */
type ResourceEndpointId = ResourceEndpointId.T
object ResourceEndpointId extends RefinedSubtype[UUID, UuidV7Constraint] {
  given CanEqual[T, T] = CanEqual.derived
}

// --- Audit log ---

/** What happened, such as `token.issued`. */
type AuditKind = AuditKind.T
object AuditKind
    extends RefinedSubtype[
      String,
      MaxLength[100] &
        DescribedAs[Match[
          "[a-z][a-z0-9_]*+(?:\\.[a-z][a-z0-9_]*+)++"
        ], "Should be two or more lower-case names separated by '.'"]
    ] {
  given CanEqual[T, T] = CanEqual.derived
}

/** The service that recorded it. */
type AuditSource = AuditSource.T
object AuditSource extends RefinedSubtype[String, Slug] {
  given CanEqual[T, T] = CanEqual.derived
}

/** Who did it. Open, because services add their own kinds. */
type ActorType = ActorType.T
object ActorType extends RefinedSubtype[String, Slug] {
  given CanEqual[T, T] = CanEqual.derived

  val User: ActorType   = ActorType("user")
  val System: ActorType = ActorType("system")
}

// --- Paging and measuring ---

/** How many rows a page has, at most 500. */
type PageLimit = PageLimit.T
object PageLimit extends RefinedSubtype[Int, Interval.Closed[1, 500]] {
  given CanEqual[T, T] = CanEqual.derived
}

/** How many rows come before a page. */
type PageOffset = PageOffset.T
object PageOffset extends RefinedSubtype[Int, Positive0] {
  given CanEqual[T, T] = CanEqual.derived
}

/** How long a step of a load test took from the moment it should have started, so that waiting for a slow server
  * counts.
  */
type IntendedLatency = IntendedLatency.T
object IntendedLatency extends RefinedSubtype[FiniteDuration, Positive0] {
  given CanEqual[T, T] = CanEqual.derived
}
