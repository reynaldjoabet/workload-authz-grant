package wag.server.postgres

import com.augustnagro.magnum.DbCodec

import wag.model.AgentLimit
import wag.server.postgres.RefinedColumn.TextType

/** Magnum's codecs for refined types, which check what they read. */
private[wag] object MagnumCodecs {
  given [T <: String: TextType] => DbCodec[T] = DbCodec[String].biMap(RefinedColumn.read[T](_), identity)

  /** Only written: the limit comes from the registration, not from the database. */
  given DbCodec[AgentLimit] =
    DbCodec[Int].biMap(AgentLimit.either(_).fold(e => throw UnreadableColumn(e), identity), identity)
}
