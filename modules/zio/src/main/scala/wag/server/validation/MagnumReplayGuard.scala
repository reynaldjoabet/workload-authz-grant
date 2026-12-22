package wag.server.validation

import com.augustnagro.magnum.magzio.TransactorZIO
import com.augustnagro.magnum.sql
import java.time.Instant
import zio.{UIO, URLayer, ZLayer}

import wag.model.{JwtId, RegistrationId}
import wag.server.postgres.MagnumCodecs.given

/** A [[ReplayGuard]] in PostgreSQL, with Magnum, for an AS with several instances. The table is in
  * `wag/postgres/V1__wag.sql`.
  *
  * An insert that finds the jti takes the row over only if it has expired. PostgreSQL locks the row for that, so of
  * several requests with one jti, on any instance, exactly one is the first.
  */
final class MagnumReplayGuard(transactor: TransactorZIO) extends ReplayGuard {

  def firstUse(registration: RegistrationId, jti: JwtId, acceptedUntil: Instant, now: Instant): UIO[Boolean] =
    transactor.connect {
      sql"""
          INSERT INTO used_jwt_id AS used (registration_id, jti, accepted_until)
          VALUES ($registration, $jti, $acceptedUntil)
          ON CONFLICT (registration_id, jti) DO UPDATE SET accepted_until = excluded.accepted_until
          WHERE used.accepted_until <= $now
        """.update.run() == 1
    }.orDie
}

object MagnumReplayGuard {
  val layer: URLayer[TransactorZIO, ReplayGuard] = ZLayer.fromFunction(MagnumReplayGuard(_))
}
