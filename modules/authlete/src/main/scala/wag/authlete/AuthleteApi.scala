package wag.authlete

/** The Authlete APIs that [[AuthleteClient]] calls.
  *
  * @param path
  *   the part of the URL after `/api/{serviceId}`
  */
enum AuthleteApi(val path: String) derives CanEqual {
  case Token                  extends AuthleteApi("/auth/token")
  case TokenIssue             extends AuthleteApi("/auth/token/issue")
  case TokenFail              extends AuthleteApi("/auth/token/fail")
  case TokenCreate            extends AuthleteApi("/auth/token/create")
  case Introspection          extends AuthleteApi("/auth/introspection")
  case ServiceGet             extends AuthleteApi("/service/get")
  case ServiceUpdate          extends AuthleteApi("/service/update")
  case BackchannelLogoutToken extends AuthleteApi("/backchannel/logout/token")
}
