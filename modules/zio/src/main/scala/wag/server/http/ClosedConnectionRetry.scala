package wag.server.http

import io.netty.handler.codec.PrematureChannelClosureException
import java.io.IOException
import java.nio.channels.ClosedChannelException
import zio.Schedule

/** Sends a GET again when the server closed the connection before it answered.
  *
  * A server closes connections that are not used for a while. If it does so just as a request is sent on one, the
  * request fails although nothing is wrong. http4s Ember sends it again by itself; zio-http does not. Never use this
  * for a POST: the server may have acted on it before it closed the connection.
  */
private[http] object ClosedConnectionRetry {

  /** Twice more, at once, as Ember does: the next connection of the pool can be closed too. */
  val schedule: Schedule[Any, String | Throwable, Any] =
    Schedule.recurs(2).whileInput[String | Throwable] {
      case e: Throwable => isClosedConnection(e)
      case _: String    => false
    }

  private def isClosedConnection(e: Throwable): Boolean = e match {
    case _: PrematureChannelClosureException | _: ClosedChannelException => true
    case e: IOException                                                  =>
      Option(e.getMessage).exists(m => m.contains("Connection reset") || m.contains("Broken pipe"))
    case _ => false
  }
}
