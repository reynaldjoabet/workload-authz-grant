package wag.server.agent

import java.time.Instant

import wag.model.*

/** The columns of `known_agent` that say when an Agent was seen, for the `AgentDirectory` of every database library.
  *
  * The nickname is a plain string because nothing has checked it yet: [[toRecord]] does.
  */
private[wag] final case class KnownAgentRow(firstSeen: Instant, lastSeen: Instant, nickname: Option[String]) {

  def toRecord(key: AgentKey): Either[UnreadableRow, AgentRecord] =
    nickname
      .map(Nickname.either)
      .fold[Either[String, Option[Nickname]]](Right(None))(_.map(Some(_)))
      .map(AgentRecord(key, firstSeen, lastSeen, _))
      .left
      .map(e => UnreadableRow(s"known_agent $key: nickname: $e"))
}

/** A stored row that breaks a rule of its type. Someone has to correct it, so it fails the request. */
private[wag] final class UnreadableRow(message: String) extends RuntimeException(message)
