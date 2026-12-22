package wag.server.validation

import io.getquill.*
import io.getquill.jdbczio.Quill
import java.time.Instant
import zio.{UIO, URLayer, ZLayer}

import wag.model.{JwtId, RegistrationId}
import wag.server.postgres.QuillCodecs.given

/** A [[ReplayGuard]] in PostgreSQL, with Quill, for an AS with several instances. The table is in
  * `wag/postgres/V1__wag.sql`.
  *
  * An insert that finds the jti takes the row over only if it has expired. PostgreSQL locks the row for that, so of
  * several requests with one jti, on any instance, exactly one is the first.
  *
  * The statement is SQL text, because Quill's `onConflictUpdate` has no `WHERE`.
  */
final class QuillReplayGuard(quill: Quill.Postgres[SnakeCase]) extends ReplayGuard {
  import quill.*

  def firstUse(registration: RegistrationId, jti: JwtId, acceptedUntil: Instant, now: Instant): UIO[Boolean] =
    run(sql"""
      INSERT INTO used_jwt_id AS used (registration_id, jti, accepted_until)
      VALUES (${lift(registration)}, ${lift(jti)}, ${lift(acceptedUntil)})
      ON CONFLICT (registration_id, jti) DO UPDATE SET accepted_until = excluded.accepted_until
      WHERE used.accepted_until <= ${lift(now)}
    """.as[Insert[Unit]]).map(_ == 1).orDie
}

object QuillReplayGuard {
  val layer: URLayer[Quill.Postgres[SnakeCase], ReplayGuard] = ZLayer.fromFunction(QuillReplayGuard(_))
}
