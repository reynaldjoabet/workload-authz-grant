package wag.server.validation

import cats.effect.MonadCancelThrow
import io.github.iltotore.iron.doobie.given
import java.time.Instant
import org.typelevel.doobie.*
import org.typelevel.doobie.implicits.*
import org.typelevel.doobie.postgres.implicits.*

import wag.model.{JwtId, RegistrationId}

/** A [[ReplayGuard]] in PostgreSQL, with doobie, for an AS with several instances. The table is in
  * `wag/postgres/V1__wag.sql`.
  *
  * An insert that finds the jti takes the row over only if it has expired. PostgreSQL locks the row for that, so of
  * several requests with one jti, on any instance, exactly one is the first.
  */
final class DoobieReplayGuard[F[_]: MonadCancelThrow](transactor: Transactor[F]) extends ReplayGuard[F] {

  def firstUse(registration: RegistrationId, jti: JwtId, acceptedUntil: Instant, now: Instant): F[Boolean] =
    sql"""
      INSERT INTO used_jwt_id AS used (registration_id, jti, accepted_until)
      VALUES ($registration, $jti, $acceptedUntil)
      ON CONFLICT (registration_id, jti) DO UPDATE SET accepted_until = excluded.accepted_until
      WHERE used.accepted_until <= $now
    """.update.run.map(_ == 1).transact(transactor)
}
