package wag.authlete

/** Request options for one call to an Authlete API.
  *
  * @param headers
  *   Custom request headers. `Accept`, `Authorization` and `Content-Type` are reserved, and left out.
  */
final case class RequestOptions(headers: Map[String, String]) derives CanEqual {

  private[authlete] def allowedHeaders: Map[String, String] =
    headers.filterNot((name, _) => RequestOptions.Reserved.exists(_.equalsIgnoreCase(name)))
}

object RequestOptions {

  // Some header keys are reserved.
  private val Reserved = List("Accept", "Authorization", "Content-Type")

  val Empty: RequestOptions = RequestOptions(Map.empty)
}
