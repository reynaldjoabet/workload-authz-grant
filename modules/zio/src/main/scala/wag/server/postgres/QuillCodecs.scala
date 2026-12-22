package wag.server.postgres

import io.getquill.MappedEncoding

import wag.server.postgres.RefinedColumn.TextType

/** Quill's encodings for refined types, which check what they read. */
private[wag] object QuillCodecs {
  given [T <: String: TextType] => MappedEncoding[String, T] = MappedEncoding(RefinedColumn.read[T](_))
  given [T <: String: TextType] => MappedEncoding[T, String] = MappedEncoding(identity)
}
