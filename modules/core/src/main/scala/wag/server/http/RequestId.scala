package wag.server.http

import io.github.iltotore.iron.*
import io.github.iltotore.iron.constraint.all.*
import java.util.UUID

/** Names one request, in its response (`X-Request-Id`) and in every line logged while it is answered, so a caller who
  * reports a failure can be matched to the log.
  *
  * A caller or a proxy may choose it. It is only a label: it proves nothing about who sent the request, and two
  * requests can have the same one. The characters are limited because it is written to the log, where a line break or a
  * very long value could forge or drown other lines.
  */
type RequestId = RequestId.T
object RequestId
    extends RefinedSubtype[
      String,
      DescribedAs[Match["[A-Za-z0-9._-]{1,128}"], "Should be 1 to 128 letters, digits, '.', '_' or '-'"]
    ] {
  given CanEqual[T, T] = CanEqual.derived

  val HeaderName: String = "X-Request-Id"

  /** The key it has in the log context. */
  val LogKey: String = "requestId"

  /** The id a request came with, or None if it has none that can be used. */
  def fromHeader(value: Option[String]): Option[RequestId] = value.flatMap(option)

  /** For a request that came without one. A UUID has only hexadecimal digits and `-`. */
  def fromUuid(uuid: UUID): RequestId = assume(uuid.toString)
}
