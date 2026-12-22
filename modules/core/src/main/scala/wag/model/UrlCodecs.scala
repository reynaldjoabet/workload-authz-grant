package wag.model

import com.github.plokhotnyuk.jsoniter_scala.core.JsonValueCodec
import io.github.iltotore.iron.jsoniter.{given, *}

// The JSON codecs of the URL types, which check what they read. A class with such a field uses these, and must not
// import iron's `jsoniter.given` for them: the URL rules are macros of this module (UriChecks), and expanding one inside
// jsoniter's own macro fails a clean build with a SuspendException. Here they expand on their own, so the compiler can
// postpone this file until the macros are compiled. In a file of its own, because postponing RefinedTypes.scala can
// crash the compiler (Scala 3.9.0, StaleSymbolException).

private[wag] given issuerIdCodec: JsonValueCodec[IssuerId] = refinedTypeCodec[IssuerId]

private[wag] given httpsUrlCodec: JsonValueCodec[HttpsUrl] = refinedTypeCodec[HttpsUrl]
