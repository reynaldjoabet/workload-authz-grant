package wag.authlete

/** Why a call to an Authlete API gave no usable answer. All of them are for the log: the client application gets a
  * fixed 500 response.
  */
enum AuthleteError derives CanEqual {

  /** No answer in time, or one with an HTTP status outside 200 to 299. */
  case CallFailed(api: AuthleteApi, detail: String)

  /** The answer is not the JSON it should be. */
  case UnreadableResponse(api: AuthleteApi, detail: String)

  /** The value of the `action` parameter contained in a response from an Authlete API is unknown. */
  case UnknownAction(api: AuthleteApi)

  /** The API that was called. */
  def api: AuthleteApi

  def reason: String = this match {
    case CallFailed(_, detail)         => detail
    case UnreadableResponse(_, detail) => detail
    case UnknownAction(_)              => "the response has no action, or one that this version does not know"
  }
}
