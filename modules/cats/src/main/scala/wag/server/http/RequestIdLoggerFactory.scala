package wag.server.http

import cats.Monad
import cats.syntax.all.*
import org.typelevel.log4cats.{LoggerFactory, SelfAwareStructuredLogger}

/** Adds the current request's id to the context of every line. log4cats has no logger that reads a fiber's context, so
  * this is one, for the id only.
  */
private[http] final class RequestIdLoggerFactory[F[_]: Monad](
    current: F[Option[RequestId]],
    underlying: LoggerFactory[F]
) extends LoggerFactory[F] {

  def getLoggerFromName(name: String): SelfAwareStructuredLogger[F] =
    RequestIdLogger[F](current, underlying.getLoggerFromName(name))

  def fromName(name: String): F[SelfAwareStructuredLogger[F]] =
    underlying.fromName(name).map(RequestIdLogger[F](current, _))
}

private final class RequestIdLogger[F[_]: Monad](
    current: F[Option[RequestId]],
    underlying: SelfAwareStructuredLogger[F]
) extends SelfAwareStructuredLogger[F] {

  private def log(write: SelfAwareStructuredLogger[F] => F[Unit]): F[Unit] =
    current.flatMap(id => write(id.fold(underlying)(id => underlying.addContext(Map(RequestId.LogKey -> id)))))

  def isTraceEnabled: F[Boolean] = underlying.isTraceEnabled
  def isDebugEnabled: F[Boolean] = underlying.isDebugEnabled
  def isInfoEnabled: F[Boolean]  = underlying.isInfoEnabled
  def isWarnEnabled: F[Boolean]  = underlying.isWarnEnabled
  def isErrorEnabled: F[Boolean] = underlying.isErrorEnabled

  def trace(message: => String): F[Unit]                                         = log(_.trace(message))
  def trace(t: Throwable)(message: => String): F[Unit]                           = log(_.trace(t)(message))
  def trace(ctx: Map[String, String])(message: => String): F[Unit]               = log(_.trace(ctx)(message))
  def trace(ctx: Map[String, String], t: Throwable)(message: => String): F[Unit] = log(_.trace(ctx, t)(message))

  def debug(message: => String): F[Unit]                                         = log(_.debug(message))
  def debug(t: Throwable)(message: => String): F[Unit]                           = log(_.debug(t)(message))
  def debug(ctx: Map[String, String])(message: => String): F[Unit]               = log(_.debug(ctx)(message))
  def debug(ctx: Map[String, String], t: Throwable)(message: => String): F[Unit] = log(_.debug(ctx, t)(message))

  def info(message: => String): F[Unit]                                         = log(_.info(message))
  def info(t: Throwable)(message: => String): F[Unit]                           = log(_.info(t)(message))
  def info(ctx: Map[String, String])(message: => String): F[Unit]               = log(_.info(ctx)(message))
  def info(ctx: Map[String, String], t: Throwable)(message: => String): F[Unit] = log(_.info(ctx, t)(message))

  def warn(message: => String): F[Unit]                                         = log(_.warn(message))
  def warn(t: Throwable)(message: => String): F[Unit]                           = log(_.warn(t)(message))
  def warn(ctx: Map[String, String])(message: => String): F[Unit]               = log(_.warn(ctx)(message))
  def warn(ctx: Map[String, String], t: Throwable)(message: => String): F[Unit] = log(_.warn(ctx, t)(message))

  def error(message: => String): F[Unit]                                         = log(_.error(message))
  def error(t: Throwable)(message: => String): F[Unit]                           = log(_.error(t)(message))
  def error(ctx: Map[String, String])(message: => String): F[Unit]               = log(_.error(ctx)(message))
  def error(ctx: Map[String, String], t: Throwable)(message: => String): F[Unit] = log(_.error(ctx, t)(message))
}
