package wag.server.validation

import cats.effect.{MonadCancelThrow, Resource}
import cats.syntax.all.*
import io.github.iltotore.iron.skunk.given
import java.time.Instant
import skunk.data.Completion
import skunk.syntax.all.*
import skunk.{Command, Session}

import wag.model.{JwtId, RegistrationId}
import wag.server.postgres.SkunkCodecs.{given, *}

/** A [[ReplayGuard]] in PostgreSQL, with skunk, for an AS with several instances. The table is in
  * `wag/postgres/V1__wag.sql`.
  *
  * An insert that finds the jti takes the row over only if it has expired. PostgreSQL locks the row for that, so of
  * several requests with one jti, on any instance, exactly one is the first.
  */
final class SkunkReplayGuard[F[_]: MonadCancelThrow](sessions: Resource[F, Session[F]]) extends ReplayGuard[F] {
  import SkunkReplayGuard.use

  def firstUse(registration: RegistrationId, jti: JwtId, acceptedUntil: Instant, now: Instant): F[Boolean] =
    sessions.use(_.execute(use)((registration, jti, acceptedUntil, now))).map {
      case Completion.Insert(rows) => rows == 1
      case _                       => false
    }
}

object SkunkReplayGuard {
  private val use: Command[(RegistrationId, JwtId, Instant, Instant)] =
    sql"""
      INSERT INTO used_jwt_id AS used (registration_id, jti, accepted_until)
      VALUES (${column[RegistrationId]}, ${column[JwtId]}, $instant)
      ON CONFLICT (registration_id, jti) DO UPDATE SET accepted_until = excluded.accepted_until
      WHERE used.accepted_until <= $instant
    """.command
}
