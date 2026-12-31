# Refined types: `RefinedType` and `RefinedSubtype`

Most values in this library are text: issuer ids, agent ids, scopes, URLs. Each kind has its own type,
built with [iron][iron], so the compiler can tell them apart. Iron offers two ways to define one.
**This library uses `RefinedSubtype` for all of its refined types.** This page explains the difference
and why. Credentials are the exception: they are [classes that hide their value](#neither-one-hides-a-secret).

The types of the draft are defined in
[RefinedTypes.scala](../modules/core/src/main/scala/wag/model/RefinedTypes.scala). The types of an OpenID Connect server
(`ClientId`, `RedirectUri`, `UserId`, `Email`, ...) are in
[package.scala](../modules/core/src/main/scala/wag/model/package.scala); the library itself doesn't use them yet. The examples
marked "error" are checked in
[RefinedTypesSuite.scala](../modules/core/src/test/scala/wag/model/RefinedTypesSuite.scala).

## In short

```scala
object IssuerId  extends RefinedSubtype[String, IssuerUrlConstraint] // is a String
object AccountId extends RefinedType[String, Not[Blank]]             // is not a String
```

`AccountId` is made up for this page, as an example of the other kind.

- **Both** guarantee that the value was checked, and both stop you from mixing up two refined types.
- **Only `RefinedType`** also stops you from using the value as a plain `String`, unless you write
  `.value`.

| From | To | `RefinedSubtype` (`IssuerId`) | `RefinedType` (`AccountId`) |
|---|---|---|---|
| A plain `String` | The refined type | Must be checked first | Must be checked first |
| The refined type | Another refined type | Error | Error |
| The refined type | A plain `String` | **Allowed** | **Needs `.value`** |

## What both give you

These examples use:

```scala
val issuer: IssuerId   = IssuerId("https://as.saas.example")
val agent: AgentId     = AgentId("agent/7f3d9as3") // also a RefinedSubtype
val account: AccountId = AccountId("account-1")
val text: String       = "https://as.saas.example"
```

**A plain `String` is refused, even if its content is valid.** It has to be checked first:

```scala
val i: IssuerId = text                 // error
IssuerId.either(text)                  // Right(...)
IssuerId.either("http://acme.example") // Left(...): not https
```

**One refined type can't stand in for another:**

```scala
val i: IssuerId = agent              // error
val u: HttpsUrl = issuer             // error, although every issuer id is an https URL
```

**There is no cost at run time.** Both are ordinary `String`s once compiled, with no wrapper object.

## Where they differ

```scala
// RefinedSubtype: an IssuerId is a String
val s: String = issuer
issuer.startsWith("https://")
issuer == "https://as.saas.example"

// RefinedType: an AccountId is not
val s: String = account              // error
account.startsWith("account")        // error
account == "account-1"               // error, because of -language:strictEquality
val s: String = account.value        // fine
```

| | `RefinedSubtype` | `RefinedType` |
|---|---|---|
| Good for | Less clutter when calling libraries that take a `String`, such as Nimbus and http4s | Making every use as plain text visible as `.value` |
| Risk | It can be passed by mistake to anything that takes a `String` | More code to write |

### Numbers

Numbers work the same way. `ByteLimit` and `AgentLimit` are subtypes of `Int`:

```scala
object ByteLimit extends RefinedSubtype[Int, Positive] {
  given CanEqual[T, T] = CanEqual.derived
}

val limit: ByteLimit = ByteLimit(16384)
val plain: Int       = limit         // fine, no .value
"abc".length > limit                 // fine, it can be compared with an Int
ByteLimit(0)                         // error: not positive
val next: ByteLimit  = limit + 1     // error: the result is a plain Int
```

Arithmetic gives a plain `Int`, because iron can't know that the result is still positive. It has to be
checked again, with `ByteLimit.either(limit + 1)`.

### Values iron can't check while compiling

Iron checks a value while compiling only when it is a plain literal, such as `16384` or `"acme"`, and
the rule is one it can work out.

**URLs.** The rule of `HttpsUrl`, `IssuerId` and `ResourceUri` runs `java.net.URI`, which iron can't do
while compiling. The macros in [UriChecks.scala](../modules/core/src/main/scala/wag/model/UriChecks.scala) do it
instead, so a URL literal is checked like any other:

```scala
HttpsUrl("https://as.saas.example/token")      // fine
HttpsUrl("http://as.saas.example/token")       // error: Should be an https URL with a host and no fragment
HttpsUrl.either(urlFromConfig)                 // the same rule, at run time
```

**Durations.** `30.seconds` is a method call, so `PositiveDuration(30.seconds)` does not compile. `PositiveDuration`
takes the length and the unit apart instead, so the length is a literal iron can check:

```scala
PositiveDuration(30, SECONDS)                  // fine
PositiveDuration(-1, SECONDS)                  // error: Should not be negative
PositiveDuration(n, SECONDS)                   // error: n is not a literal
```

A duration known only at run time, such as one read from a config file, and a set of algorithms are
checked when they are created:

```scala
PositiveDuration.either(skew)                  // Left("Should not be negative") for a negative one
AllowedAlgorithms.either(Set(JWSAlgorithm.HS256)) // Left: HS256 shares a secret
```

`AuthorizationServerConfig` and `WipKeyResolver.http` take these types, so a bad setting fails when
the server starts, not on a token request.

## Why two subtypes of `String` can't be swapped

`IssuerId` and `ResourceUri` are both subtypes of `String`, yet neither can be used as the other. Sharing
a parent doesn't make two types the same: cats and dogs are both animals, but a cat isn't a dog.

```text
┌────────────────────────────────────┐
│               String               │
└────────────────────────────────────┘
        ▲                     ▲
        │                     │
┌───────┴──────┐      ┌───────┴──────┐
│   IssuerId   │      │ ResourceUri  │
└──────────────┘      └──────────────┘
```

The compiler only goes **up** the arrows. Getting from `IssuerId` to `ResourceUri` would mean going up to
`String` and back down, and not every `String` is a `ResourceUri`:

```scala
val text: String = issuer            // up: fine
val r: ResourceUri = text            // down: error
val r: ResourceUri = issuer          // sideways: error
```

### Where the new type comes from

Each object defines its own **opaque type**. Simplified:

```scala
object IssuerId    { opaque type T <: String = String }
object ResourceUri { opaque type T <: String = String }
```

| Part | Meaning |
|---|---|
| `opaque type T` | Creates a new type, different from every other |
| `<: String` | Tells everyone that every `T` is a `String` |
| `= String` | What it really is, known only inside that object |

Outside these objects, the compiler knows that `IssuerId.T` and `ResourceUri.T` are each *a kind of*
`String`, but not that both are *exactly* `String`. So it can't treat them as the same.

`RefinedType` leaves out the `<: String` part. Nobody outside is told that the value is a `String`,
which is why `.value` is needed.

In iron's source, the type is `A :| C` ("an `A` that satisfies `C`") rather than plain `String`:

```scala
opaque type T = A :| C               // RefinedType
opaque type T <: A :| C = A :| C     // RefinedSubtype
```

### What iron adds to an opaque type

A plain opaque type only says "this is a different type". It doesn't check what is inside. `OrderId` is
made up for this example:

```scala
object Orders {
  opaque type OrderId = String
  object OrderId { def apply(s: String): OrderId = s }
}

OrderId("")                          // accepted, although it is empty
```

A check can be written by hand. Code outside `Orders` can't turn a `String` into an `OrderId` by itself,
so if this is the only way to get one, every `OrderId` has been checked:

```scala
object Orders {
  opaque type OrderId = String
  object OrderId {
    def either(s: String): Either[String, OrderId] =
      if (s.isBlank) Left("Should not be blank") else Right(s)
  }
}
```

Iron does that part. We state the rule, and it provides the rest:

```scala
object OrderId extends RefinedSubtype[String, Not[Blank]]
```

| | Plain opaque type | Iron |
|---|---|---|
| Different from other types | Yes | Yes |
| Checks the value | Only if you write it | Yes, from the rule |
| `either`, `option`, `applyUnsafe` | You write them | Included |
| Checks fixed values while compiling | No, unless you write a macro | Yes, for rules it can work out |
| Extra cost at run time | None | None, apart from the check itself |

So **iron is an opaque type, plus a rule, plus the methods that enforce it.** A plain opaque type is
enough when any value is valid and the only goal is to keep two things apart. Nearly every value in this
library has a rule.

### A plain alias doesn't do this

Without `opaque`, a type alias is only another name for the same type, so mixing two up compiles:

```scala
type IssuerId    = String
type ResourceUri = String

val r: ResourceUri = issuer          // compiles
```

### A rule alone doesn't either

A type needs two things: a **rule**, and to be **separate** from other types. Iron's `:|` gives only the
rule, so two types with the same rule are the same type:

```scala
type AgentId   = String :| Not[Blank]
type ClaimName = String :| Not[Blank]

val c: ClaimName = agent             // compiles
```

`object AgentId extends RefinedSubtype[...]` is what makes the type separate as well.

In Scala 2, this usually took two libraries. [refined][refined] gave the rule and [newtype][newtype] gave
the separate type:

```scala
// Scala 2
@newtype case class AgentId(value: String Refined NonEmpty)
@newtype case class JwtId(value: String Refined NonEmpty)

refineV[NonEmpty](input).map(AgentId(_))   // two steps to create one
agent.value.value                          // two layers to get the String back
```

With iron, both come in one layer:

```scala
// Scala 3
type AgentId = AgentId.T
object AgentId extends RefinedSubtype[String, Not[Blank]]

AgentId.either(input)                      // one step, and an AgentId is already a String
```

| You need | Scala 2 | Scala 3 |
|---|---|---|
| Only a rule | refined | iron `:\|` |
| Only a separate type | newtype | Opaque type |
| Both | refined + newtype | iron `RefinedType` or `RefinedSubtype` |

refined is also published for Scala 3, but without the macros that check fixed values while compiling
(version 0.11.4): `val x: String Refined NonEmpty = "a"` doesn't compile there.

[refined]: https://github.com/fthomas/refined
[newtype]: https://github.com/estatico/scala-newtype

## Why this library uses `RefinedSubtype`

The values mostly go to libraries that want a `String`, such as Nimbus and http4s. With
`RefinedType`, each of those calls would need `.value`, which soon becomes a habit and stops being a
warning. The protection that matters, against unchecked values and mixed-up types, is the same.

The cost is that a value can be passed by mistake to any function that takes a `String`. If `fetchJwks`
took a `String`, then `fetchJwks(issuer)` would compile and fetch the wrong URL. It takes an
`HttpsUrl`, so that mistake is an error. The choice therefore depends on this rule for our own
functions:

> Don't take a `String` for a value that has a meaning. Give it a type.

A `String` is right for text that hasn't been checked yet (`Scope.parse`), for free text (error
descriptions), and for values with no fixed format (`PermissionRule.value`).

### Calling libraries

That rule can't cover libraries, because we don't choose what their functions take. Nimbus's `subject`
accepts any `String`, so this compiles, although it gives every agent the same `sub`:

```scala
JWTClaimsSet.Builder()
  .issuer(issuer)
  .subject(issuer)                   // wrong: should be agent
```

`RefinedType` wouldn't prevent it: `.subject(issuer.value)` is just as wrong and also compiles.

**Put the library call inside one function that asks for the right types:**

```scala
def wagClaims(issuer: IssuerId, agent: AgentId, audience: IssuerId): JWTClaimsSet =
  JWTClaimsSet.Builder()
    .issuer(issuer)
    .subject(agent)
    .audience(audience)
    .build()

wagClaims(issuer, agent, audience)   // fine
wagClaims(issuer, issuer, audience)  // error: needs an AgentId
```

Callers never see the builder, so they can't pick the wrong method on it. The library is called in one
place, which is checked once and covered by a test.

In this library, that function is `WorkloadIdentityProvider.issueWag`:

```scala
def issueWag(agent: AgentId, audience: IssuerId, ...)
```

**Types can't tell apart two parameters of the same type.** `issuer` and `audience` are both an
`IssuerId`, so swapping them compiles. Name the arguments when that can happen:

```scala
wagClaims(audience, agent, issuer)   // wrong, but compiles
wagClaims(issuer = issuer, agent = agent, audience = audience)
```

`issueWag` avoids this: the issuer belongs to the `WorkloadIdentityProvider`, so `audience` is the only
`IssuerId` it takes.

#### Why not extension methods?

Adding typed methods to the builder looks simpler, but it only helps those who remember to use them.
The library's own methods are still there:

```scala
extension (b: JWTClaimsSet.Builder) {
  def withAgent(agent: AgentId): JWTClaimsSet.Builder = b.subject(agent)
}

builder.withAgent(issuer)            // error: needs an AgentId
builder.subject(issuer)              // still compiles
```

Giving the extension the library's name doesn't replace the original:

```scala
extension (b: JWTClaimsSet.Builder) {
  def subject(agent: AgentId): JWTClaimsSet.Builder = b.subject(agent)
}

builder.subject(issuer)              // still calls Nimbus's version
```

Scala prefers a type's own method over an extension whenever the arguments fit. An `IssuerId` is a
`String`, so they always do.

## Neither one hides a secret

Both kinds print as the plain value, because at run time they are plain strings:

```scala
s"$issuer $account"                  // "https://as.saas.example account-1"
```

So a refined type doesn't keep a credential out of the logs. For that, use a class with its own
`toString`. `AccessToken` and `Assertion` are written this way:

```scala
final class AccessToken private (value: String :| (Not[Blank] & VisibleAscii))
    extends TextCredential[Not[Blank] & VisibleAscii](value)
object AccessToken extends TextCredentialCompanion[AccessToken, Not[Blank] & VisibleAscii](new AccessToken(_))

AccessToken.either(raw).map(token => s"token: $token")
// Right("token: AccessToken([redacted])") for valid input
```

This also covers the classes that contain it: printing a whole `TokenResponse` or `IssuedAccessToken` shows
`AccessToken([redacted])` for the token.

**It isn't a `case class`.** A case class is a `Product`: its fields can be listed without calling
`toString`. munit does that to show why two values differ, and so do some logging and debugging tools,
so the token would show up there even with its `toString` replaced.

Use `AccessToken.either(raw)` in place of `AccessToken(raw)`. Iron rejects empty, blank, or
non-printable-ASCII text (RFC 6749 appendix A.12). The issuer can choose an opaque token or a signed JWT.
`Assertion.either(raw)` checks the stricter `CompactJws` rule. Both wrappers inherit redaction and
constant-time text comparison from `TextCredential`. Reading `.value` exposes the credential.

### Why not an opaque type?

Iron's types *are* opaque types, so writing one by hand has the same problem. `opaque` exists only
while compiling. At run time the token is an ordinary `String` and prints like one:

```scala
opaque type AccessToken = String

println(token)                       // the full token
```

An extension method doesn't fix it:

```scala
extension (t: AccessToken) def toString: String = "[redacted]"

token.toString                       // still the full token
```

Every value already has a `toString`, and Scala prefers a built-in method over an extension. The
compiler warns that this one "will never be selected". To change how a value prints, it has to be an
object of its own at run time, which means a class. That costs one small object per token, far less
than signing it.

| | Separate type | Checks the content | Can hide itself when printed |
|---|---|---|---|
| `opaque type` | Yes | No, unless you write it | No |
| iron: an opaque type plus checks | Yes | Yes | No |
| `case class` with its own `toString` | Yes | No, unless you add it | Only from `toString` |
| Plain `final class` with its own `toString` | Yes | No, unless you add it | **Yes** |

So: **iron to check a value, a class to hide it.**

`Assertion` needs both. It is a credential, so it is a class, and it comes from outside, so the only way
to get one from text is `Assertion.either`, which checks its shape. `issueWag` returns one too, so a WAG
is hidden from the moment it is signed. Write `.value` where the JWT itself is sent.

## Fixed sets of values

When only a few values are possible, use an `enum` instead. `OAuthErrorCode` lists the error codes the
token endpoint can return, so a misspelled code doesn't compile:

```scala
OAuthError(OAuthErrorCode.InvalidGrant, "assertion has expired")
OAuthErrorCode.InvalidGrant.value    // "invalid_grant", as it is sent
```

[iron]: https://github.com/Iltotore/iron
