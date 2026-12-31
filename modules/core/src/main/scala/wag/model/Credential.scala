package wag.model

import io.github.iltotore.iron.*
import java.security.MessageDigest
import java.util.Arrays

/** A credential whose text met `Rule`. It is a class around the checked text, and not a refined type, because a refined
  * type prints its value: see [[Assertion]]. [[value]] is the credential itself, for the code that sends or checks it.
  */
private[wag] abstract class TextCredential[Rule](val value: String :| Rule) {
  override def toString: String = s"${getClass.getSimpleName}([redacted])"

  override def equals(other: Any): Boolean = other match {
    case that: TextCredential[?] => (getClass eq that.getClass) && ConstantTimeEquality.areEqual(value, that.value)
    case _                       => false
  }

  override def hashCode: Int = value.hashCode
}

/** The companion of a [[TextCredential]]. It has no `apply` for literals: a credential is not written in the code. */
private[wag] abstract class TextCredentialCompanion[C <: TextCredential[Rule], Rule](build: (String :| Rule) => C)(using
    rule: RuntimeConstraint[String, Rule]
) {
  given CanEqual[C, C] = CanEqual.derived

  def either(value: String): Either[String, C] =
    Either.cond(rule.test(value), build(value.assume[Rule]), rule.message)

  /** For library-generated text. Failure indicates an internal error. Never include the credential in the error. */
  private[wag] def generated(value: String): C =
    either(value).fold(message => throw new IllegalStateException(message), identity)
}

/** The same as [[TextCredential]] for bytes, such as a key. */
private[model] abstract class ByteCredential[Rule](val value: IArray[Byte] :| Rule) {
  private def copy: Array[Byte] = IArray.genericWrapArray(value).toArray

  override def toString: String = s"${getClass.getSimpleName}([redacted])"

  override def equals(other: Any): Boolean = other match {
    case that: ByteCredential[?] => (getClass eq that.getClass) && MessageDigest.isEqual(copy, that.copy)
    case _                       => false
  }

  override def hashCode: Int = Arrays.hashCode(copy)
}

/** The companion of a [[ByteCredential]]. */
private[model] abstract class ByteCredentialCompanion[C <: ByteCredential[Rule], Rule](
    build: (IArray[Byte] :| Rule) => C
)(using rule: RuntimeConstraint[IArray[Byte], Rule]) {
  given CanEqual[C, C] = CanEqual.derived

  def either(value: IArray[Byte]): Either[String, C] =
    Either.cond(rule.test(value), build(value.assume[Rule]), rule.message)
}
