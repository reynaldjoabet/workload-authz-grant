package wag

/** Identifiers fixed by draft-carleton-workload-authz-grant-02. */
object Wag {

  /** JOSE `typ` header value a WAG MUST carry (section 5.1). The registered media type is this with an `application/`
    * prefix (IANA 11.1).
    */
  val JwtType: String = "oauth-wag+jwt"

  /** The RFC 7523 grant type the WAG is presented with (section 5). */
  val GrantType: String = "urn:ietf:params:oauth:grant-type:jwt-bearer"

  /** Token type URI, e.g. for RFC 8693 token exchange at the WIP (section 5, IANA 11.2). */
  val TokenTypeUri: String = "urn:ietf:params:oauth:token-type:wag"

  /** Value for `authorization_grant_profiles_supported` in AS metadata (section 8). */
  val GrantProfile: String = "urn:ietf:params:oauth:grant-profile:wag"

  /** Claims that the WAG profile itself defines; extra claims may not reuse these names. */
  val ReservedClaims: Set[String] =
    Set("iss", "sub", "aud", "exp", "iat", "nbf", "jti", "scope", "nickname")
}
