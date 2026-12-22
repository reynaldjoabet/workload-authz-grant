package wag.server.postgres

import io.github.iltotore.iron.RefinedType

/** The check behind the codecs of Magnum and Quill, which have no iron module. */
private[wag] object RefinedColumn {

  /** What iron knows about a refined string type. */
  type TextType[T] = RefinedType.Mirror[T] { type BaseType = String }

  /** Checks a text column. Both libraries expect a codec to report an error by throwing. */
  def read[T](value: String)(using text: TextType[T]): T =
    // T is the type the mirror checks for, which the compiler can't see. iron's own codecs cast here too.
    text.ops.either(value).fold(e => throw UnreadableColumn(s"$value: $e"), _.asInstanceOf[T])
}

/** A stored value that breaks the rule of its type. Someone has to correct it, so it fails the request. */
private[wag] final class UnreadableColumn(message: String) extends RuntimeException(message)
