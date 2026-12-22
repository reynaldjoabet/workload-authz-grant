package wag.server.validation

import cats.effect.{MonadCancelThrow, Resource}
import cats.syntax.all.*
import java.time.{Instant, OffsetDateTime, ZoneOffset}
import skunk.codec.all.{text, timestamptz}
import skunk.data.Completion
import skunk.syntax.all.*
import skunk.{Command, Session}

import wag.model.{JwtId, RegistrationId}

/** A [[ReplayGuard]] in PostgreSQL, with skunk, for an AS with several instances. The table is in
  * `wag/postgres/V1__wag.sql`.
  *
  * An insert that finds the jti takes the row over only if it has expired. PostgreSQL locks the row for that, so of
  * several requests with one jti, on any instance, exactly one is the first.
  */
final class SkunkReplayGuard[F[_]: MonadCancelThrow](sessions: Resource[F, Session[F]]) extends ReplayGuard[F] {
  import SkunkReplayGuard.use

  def firstUse(registration: RegistrationId, jti: JwtId, acceptedUntil: Instant, now: Instant): F[Boolean] =
    sessions
      .use(_.execute(use)((registration, jti, acceptedUntil.atOffset(ZoneOffset.UTC), now.atOffset(ZoneOffset.UTC))))
      .map {
        case Completion.Insert(rows) => rows == 1
        case _                       => false
      }
}

object SkunkReplayGuard {
  private val use: Command[(String, String, OffsetDateTime, OffsetDateTime)] =
    sql"""
      INSERT INTO used_jwt_id AS used (registration_id, jti, accepted_until)
      VALUES ($text, $text, $timestamptz)
      ON CONFLICT (registration_id, jti) DO UPDATE SET accepted_until = excluded.accepted_until
      WHERE used.accepted_until <= $timestamptz
    """.command
}
