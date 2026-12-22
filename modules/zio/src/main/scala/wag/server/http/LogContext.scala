package wag.server.http

import zio.ZIOAspect

/** Details of a log line as annotations, so the message stays the same and the lines can be searched. */
private[http] object LogContext {
  def kv(pairs: (String, Any)*): ZIOAspect[Nothing, Any, Nothing, Any, Nothing, Any] =
    ZIOAspect.annotated(pairs.map((key, value) => key -> value.toString)*)
}
