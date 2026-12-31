# workload-authz-grant

A Scala 3 implementation of the **Workload Authorization Grant (WAG)**,
[draft-carleton-workload-authz-grant-02][wag] (2 November 2026).

WAG lets a workload, such as an AI agent running on a platform, get OAuth access tokens from a
third-party authorization server **without anyone registering that workload there first**:

1. An administrator of the authorization server (AS) trusts the platform's **Workload Identity
   Provider (WIP)** once, by its issuer id and signing keys.
2. The platform creates agents freely, and the AS never hears about them.
3. An agent gets a short-lived signed JWT (the **WAG**: `typ: oauth-wag+jwt`, `sub` = the agent,
   `aud` = the AS) from its WIP.
4. The agent presents the WAG to the AS's token endpoint with the RFC 7523 `jwt-bearer` grant and
   no client credentials. The AS checks it against the registered keys, applies its own policy and
   returns a short-lived access token, never a refresh token.

This library implements both sides: the **WIP**, which issues WAGs, and the **AS**, which checks
them and issues access tokens. On the AS side that covers registration, key discovery, validation,
replay protection, agent tracking, policy, token issuance, metadata and HTTP routes.

It comes in two versions that follow the same rules. Pick the one for your effect library, not both:
they use the same package and class names.

| Module | Artifact | For | Packages |
|---|---|---|---|
| `modules/cats` | `workload-authz-grant-cats` | cats-effect, http4s, log4cats | `wag.provider`, `wag.server` |
| `modules/zio` | `workload-authz-grant-zio` | ZIO 2, zio-http | `wag.provider`, `wag.server` |
| `modules/core` | `workload-authz-grant-core` | both of them; no effect library | `wag`, `wag.model`, and the shared types in `wag.server` |

A fourth module, `modules/authlete` (`workload-authz-grant-authlete`), is for authorization servers that run on
[Authlete](https://www.authlete.com). Its token endpoint leaves the WAG checks to Authlete's servers instead of
making them with `core`. It is a Scala port of what Authlete's Java libraries do, for ZIO only: see
[docs/wag-in-authlete.md](docs/wag-in-authlete.md).

Every check, limit and error message of the library's own server is in `core`, so `cats` and `zio` can't drift apart. `cats` and `zio` add
the effects: the clock, key fetching, state, logging and HTTP.

> **Status:** the draft is an individual Internet-Draft, not a working-group document, so it may
> still change. This code follows -02, and its version is `0.1.0-SNAPSHOT`.

## Documentation

- [docs/workload-authz-grant-explained.md](docs/workload-authz-grant-explained.md): how WAG works,
  with diagrams of the flow, the JWT and the AS's checks.
- [docs/wag-and-token-exchange.md](docs/wag-and-token-exchange.md): how WAG relates to OAuth 2.0
  Token Exchange (RFC 8693), and where the two meet.
- [docs/wag-in-codex.md](docs/wag-in-codex.md): how OpenAI's Codex gets WAGs through a company's
  broker, and what it would take to work with this library.
- [docs/wag-in-agentgateway.md](docs/wag-in-agentgateway.md): how agentgateway gets and presents WAGs
  for the workloads behind it, and what to match when this library is the AS. Ends with references on
  WAG in general.
- [docs/wag-in-authlete.md](docs/wag-in-authlete.md): how Authlete supports WAG, how to use it from Scala with
  `modules/authlete`, and how it compares with the draft. [Their original comments](docs/wag-in-authlete-comments.md) are kept word
  for word.
- [docs/refined-types.md](docs/refined-types.md): how the code uses refined types, and why they are all
  `RefinedSubtype`.
- [docs/zio-http-explained.md](docs/zio-http-explained.md): how zio-http works, with diagrams: handlers,
  routes, errors, middlewares and aspects, and the server. For readers of the ZIO module.

## Build and test

Requires a JDK (tested on 25), sbt 2.1.3 and, for the tests, a running Docker. The project uses Scala 3.9.0 with strict compiler
options (`-language:strictEquality`, `-Wvalue-discard`, `-Wnonunit-statement`).

```sh
sbt --client compile
sbt --client test
```

## Example with cats-effect

Both sides in one program. This is
[ReadmeExampleSuite](modules/cats/src/test/scala/wag/ReadmeExampleSuite.scala), so it's compiled and
run with the tests.

```scala
import cats.effect.IO
import com.nimbusds.jose.jwk.Curve
import com.nimbusds.jose.jwk.gen.ECKeyGenerator
import io.github.iltotore.iron.*
import wag.Wag
import wag.model.*
import wag.provider.WorkloadIdentityProvider
import wag.server.AuthorizationServerConfig
import wag.server.policy.{ClaimMappingPolicy, PermissionRule}
import wag.server.registration.{KeySource, WipKeyResolver, WipRegistration, WipRegistrations}
import wag.server.token.{JwtAccessTokenIssuer, OAuthError, TokenEndpoint, TokenResponse}

// Platform side: the Workload Identity Provider
val wipKey = ECKeyGenerator(Curve.P_256).keyID("key-2026-10").generate()
val wip = WorkloadIdentityProvider[IO](
  IssuerId("https://acme.agents.platform.example"),
  wipKey
)

// Authorization server side
val config = AuthorizationServerConfig(
  issuer = IssuerId("https://as.saas.example"),
  tokenEndpoint = HttpsUrl("https://as.saas.example/token")
)
// Trust the WIP once. In production use KeySource.IssuerMetadata with WipKeyResolver.http.
val acme = WipRegistration(RegistrationId("acme"), wip.issuer, KeySource.Jwks(wip.publicJwks))
// Agents whose `roles` claim holds "databases-team" may read tickets.
val policy = ClaimMappingPolicy[IO](
  Map(
    acme.id -> List(
      PermissionRule(
        PolicyClaimName("roles"),
        "databases-team",
        ResourceUri("https://api.saas.example/"),
        Set(Scope("tickets:read"))
      )
    )
  )
)
val asKey = ECKeyGenerator(Curve.P_256).keyID("as-1").generate()

val program: IO[Either[OAuthError, TokenResponse]] =
  for {
    endpoint <- TokenEndpoint.inMemory[IO](
      config,
      WipRegistrations.unsafe(acme),
      WipKeyResolver.static[IO],
      policy,
      JwtAccessTokenIssuer[IO](config, asKey)
    )
    // An agent the AS has never heard of asks its WIP for a WAG ...
    wag <- wip.issueWag(
      AgentId("agent/7f3d9as3"),
      audience = config.issuer,
      claims = Map(ClaimName("roles") -> List("databases-team"))
    )
    // ... and trades it for an access token, with no client registration.
    result <- endpoint.handle(Map("grant_type" -> List(Wag.GrantType), "assertion" -> List(wag.value)))
  } yield result
```

To serve it over HTTP, mount
`AuthorizationServerRoutes(endpoint, AuthorizationServerMetadata.from(config))`. This gives
`POST /token` and `GET /.well-known/oauth-authorization-server`.

## Example with ZIO

The same program. This is
[ReadmeExampleSpec](modules/zio/src/test/scala/wag/ReadmeExampleSpec.scala). Errors are typed:
`issueWag` fails with a `WagIssuanceError` and `handle` with an `OAuthError`.

```scala
import com.nimbusds.jose.jwk.Curve
import com.nimbusds.jose.jwk.gen.ECKeyGenerator
import zio.{ZIO, ZLayer}
import wag.Wag
import wag.model.*
import wag.provider.WorkloadIdentityProvider
import wag.server.AuthorizationServerConfig
import wag.server.policy.{ClaimMappingPolicy, PermissionRule}
import wag.server.registration.{KeySource, WipKeyResolver, WipRegistration, WipRegistrations}
import wag.server.token.{JwtAccessTokenIssuer, TokenEndpoint}

// Platform side: the Workload Identity Provider
val wipKey = ECKeyGenerator(Curve.P_256).keyID("key-2026-10").generate()
val wip = WorkloadIdentityProvider(IssuerId("https://acme.agents.platform.example"), wipKey)

// Authorization server side
val config = AuthorizationServerConfig(
  issuer = IssuerId("https://as.saas.example"),
  tokenEndpoint = HttpsUrl("https://as.saas.example/token")
)
// Trust the WIP once. In production use KeySource.IssuerMetadata with WipKeyResolver.http.
val acme = WipRegistration(RegistrationId("acme"), wip.issuer, KeySource.Jwks(wip.publicJwks))
// Agents whose `roles` claim holds "databases-team" may read tickets.
val rules = Map(
  acme.id -> List(
    PermissionRule(
      PolicyClaimName("roles"),
      "databases-team",
      ResourceUri("https://api.saas.example/"),
      Set(Scope("tickets:read"))
    )
  )
)
val asKey = ECKeyGenerator(Curve.P_256).keyID("as-1").generate()

val authorizationServer = ZLayer.make[TokenEndpoint](
  TokenEndpoint.inMemory,
  WipKeyResolver.static,
  ClaimMappingPolicy.layer(rules),
  JwtAccessTokenIssuer.layer(asKey),
  ZLayer.succeed(config),
  ZLayer.succeed(WipRegistrations.unsafe(acme))
)

val program =
  for {
    // An agent the AS has never heard of asks its WIP for a WAG ...
    wag <- wip.issueWag(
      AgentId("agent/7f3d9as3"),
      audience = config.issuer,
      claims = Map(ClaimName("roles") -> List("databases-team"))
    )
    // ... and trades it for an access token, with no client registration.
    token <- ZIO.serviceWithZIO[TokenEndpoint](
      _.handle(Map("grant_type" -> List(Wag.GrantType), "assertion" -> List(wag.value)))
    )
  } yield token

program.provide(authorizationServer)
```

To serve it over HTTP and fetch the WIP's keys from its metadata:

```scala
import zio.Layer
import zio.http.*
import zio.http.netty.NettyConfig

// Client.default accepts any TLS certificate. Without `ssl` here, anyone on the network path could
// answer the key fetch with keys of their own and sign WAGs this server accepts.
// The WIP's metadata says where its keys are: the resolver refuses addresses inside your network.
val verifyingClient: Layer[Throwable, Client] =
  (ZLayer.succeed(Client.Config.default.ssl(ClientSSLConfig.FromSystemTrustStore)) ++
    ZLayer.succeed(NettyConfig.defaultWithFastShutdown) ++
    OutgoingAddressResolver.layer(OutgoingAddresses.PublicOnly)) >>> Client.live

Server
  .serve(AuthorizationServerRoutes(AuthorizationServerMetadata.from(config)))
  .provide(
    Server.default, // configure TLS here, or in a proxy in front of it
    TokenEndpoint.inMemory,
    WipKeyResolver.http,
    ZLayer.succeed(WipKeyFetchConfig.Default),
    verifyingClient,
    ClaimMappingPolicy.layer(rules),
    JwtAccessTokenIssuer.layer(asKey),
    ZLayer.succeed(config),
    ZLayer.succeed(registrations)
  )
```

With more than one node, use `TokenEndpoint.layer` and `WagValidator.layer` with your own `ReplayGuard`
and `AgentDirectory` layers instead of `TokenEndpoint.inMemory`. There is one of each for PostgreSQL per database
library (see [Shared storage](#shared-storage)).

## Shared storage

Four pairs of `ReplayGuard` and `AgentDirectory` keep their data in PostgreSQL, so that several nodes share it. They work
the same way and pass the same tests as the in-memory pair, so choose by library:

| Module | Library | Classes |
|---|---|---|
| cats | doobie | `DoobieReplayGuard`, `DoobieAgentDirectory` |
| cats | skunk | `SkunkReplayGuard`, `SkunkAgentDirectory` |
| zio | Magnum | `MagnumReplayGuard`, `MagnumAgentDirectory` |
| zio | Quill | `QuillReplayGuard`, `QuillAgentDirectory` |

- The libraries are optional dependencies: add the one you use to your own build (versions in
  [project/Dependencies.scala](project/Dependencies.scala)).
- Every value with a rule is read and written as its iron type, and the codec checks what it reads: iron's own for
  doobie and skunk (add `iron-doobie` or `iron-skunk` as well), ours for Magnum and Quill.
- The tables are in [V1__wag.sql](modules/core/src/main/resources/wag/postgres/V1__wag.sql). Run it with your own
  migrations. Expired `jti` rows stay until a job of yours deletes them, 1,000 at a time; the statement is in that file.
- Magnum and Quill can't stop a running query when its fiber is interrupted. Set PostgreSQL's `statement_timeout`.

## Layout

Packages follow the roles and sections of the draft. `cats` and `zio` depend on `core`, and never on
each other.

```text
modules/core/src/main/scala/wag/
├── Wag.scala                          identifiers fixed by the draft (typ, grant type, URIs)
├── ScopeExamples.scala                example scopes, ours and real providers' (not in the draft)
├── model/                             types both sides share
│   ├── Assertion.scala                a signed JWT (a WAG); hides its value when printed
│   ├── ConstantTimeEquality.scala     compares credentials in constant time
│   ├── RefinedTypes.scala             iron refined types: IssuerId, AgentId, JwtId, ...
│   ├── package.scala                  iron types of an OpenID Connect server: ClientId, UserId, Email, ...
│   ├── Credential.scala               the base of its credentials; hides their value when printed
│   ├── VerificationKeys.scala         a JWK Set with no RSA key under 2048 bits
│   ├── IssuerMetadata.scala           the metadata a WIP publishes and an AS reads
│   ├── Constraints.scala              iron constraints for URLs, durations and algorithms
│   ├── UriChecks.scala                the URI rules, run on literals while compiling
│   ├── UrlCodecs.scala                the JSON codecs of the URL types
│   └── DifferentiatingClaim.scala     claim + value that tell WIPs on one issuer apart
├── provider/                          the Platform side (section 5.1)
│   ├── WagSigner.scala                builds and signs WAGs
│   └── WagIssuanceError.scala         why a WAG could not be issued
└── server/                            the authorization server side
    ├── AuthorizationServerConfig.scala
    ├── registration/                  section 6.1: trusting a WIP
    │   ├── WipRegistration.scala      a WIP registration and its KeySource
    │   ├── WipRegistrations.scala     the trusted set; at most one match per assertion
    │   ├── WipKeyFetchConfig.scala    cache times, timeout and size limit
    │   ├── WipKeyDocuments.scala      RFC 8414 / OIDC metadata and JWK Sets
    │   ├── WipKeyCache.scala          when to fetch, and when to use older keys
    │   └── KeyFetchLog.scala          what is logged about it
    ├── agent/                         sections 4 and 6.1: identifying agents
    │   ├── AgentKey.scala             (registration, sub), never sub alone
    │   ├── AgentRecord.scala          what the AS knows about an agent
    │   ├── KnownAgentRow.scala        the same, as a database stores it
    │   └── KnownAgents.scala          accepted on first assertion, optional cap
    ├── validation/                    sections 5.1 and 6.1: checking a WAG
    │   ├── WagChecks.scala            typ, iss, signature, aud, exp, iat, jti, scope
    │   ├── SignatureVerifiedWag.scala a WAG whose signature was checked, but not its claims
    │   ├── WagClaims.scala            the checked claims and ValidatedWag
    │   ├── WagError.scala             why a WAG was rejected
    │   └── UsedJwtIds.scala           which jti values were used
    ├── policy/                        section 6.2: what an agent may get
    │   ├── PolicyDecision.scala       GrantedAccess and PolicyDenial
    │   └── PermissionRule.scala       claims such as roles mapped to scopes per resource
    ├── token/                         sections 5 and 7: the token endpoint
    │   ├── TokenRequest.scala         the jwt-bearer request: assertion, resource, scope
    │   ├── TokenRequestRules.scala    required resource, narrowed scope
    │   ├── TokenResponse.scala
    │   ├── AccessToken.scala          hides its value when printed
    │   ├── AccessTokenSigner.scala    signed JWT access tokens, capped at the WAG's exp
    │   └── OAuthError.scala           RFC 6749 errors that say who must act
    ├── metadata/                      section 8
    │   └── AuthorizationServerMetadata.scala
    └── http/
        ├── TokenEndpointBodies.scala  the JSON and headers of token responses
        └── RequestId.scala            the X-Request-Id rule: what is safe to log
```

`modules/cats/src/main/scala/wag/` and `modules/zio/src/main/scala/wag/` have the same files,
except for the last four and the PostgreSQL stores:

```text
├── provider/WorkloadIdentityProvider.scala    issues WAGs, publishes keys and metadata
└── server/
    ├── registration/WipKeyResolver.scala      static keys, or fetched over HTTPS and cached
    ├── agent/AgentDirectory.scala             interface and in-memory store
    ├── agent/*AgentDirectory.scala            PostgreSQL: Doobie, Skunk (cats); Magnum, Quill (zio)
    ├── postgres/*Codecs.scala                 columns as iron types, for the libraries that need it
    ├── validation/ReplayGuard.scala           interface and in-memory store
    ├── validation/*ReplayGuard.scala          PostgreSQL: Doobie, Skunk (cats); Magnum, Quill (zio)
    ├── validation/WagValidator.scala          runs WagChecks with keys and stores
    ├── policy/AuthorizationPolicy.scala       the policy interface
    ├── policy/ClaimMappingPolicy.scala        a policy made of PermissionRules
    ├── token/AccessTokenIssuer.scala          interface, and signed JWTs
    ├── token/TokenEndpoint.scala              handles a TokenRequest, returns a TokenResponse
    ├── http/AuthorizationServerRoutes.scala   POST /token, AS metadata
    ├── http/CommonHttpClient.scala            fetches JSON with a size limit and a timeout
    ├── http/RequestIdMiddleware.scala         X-Request-Id on every response and log line
    ├── http/RequestIdLoggerFactory.scala      cats only: log4cats loggers that add the id
    ├── http/JsoniterEntityCodec.scala         cats only: http4s bodies with jsoniter-scala
    ├── http/LogContext.scala                  zio only: log details as annotations
    └── http/FormBody.scala                    zio only: form decoding that keeps repeated values
```

The tests mirror this layout under each module's `src/test/scala/`, with shared fixtures in `testkit/`.

## How the draft maps to the code

| Draft | Rule | Code |
|---|---|---|
| §4 | Agent Identifier: opaque, unique within the WIP, compared case-sensitively; records are kept by (registration, `sub`) | `model.AgentId`, `server.agent.AgentKey` |
| §5 | `jwt-bearer`, `assertion`, `resource` RECOMMENDED, no client registration per agent, no refresh token | `server.token.TokenRequest`, `server.token.TokenEndpoint` |
| §5.1 | `typ: oauth-wag+jwt`; `iss`, `sub`, `aud`, `exp`, `iat`, `jti` required; `scope`, `nickname` optional | `provider.WorkloadIdentityProvider`, `server.validation.WagValidator` |
| §6.1 | Match exactly one registration by `iss`; keys only from that registration; reject other `typ`; `sub` and `jti` only mean something within it | `server.registration`, `server.validation.WagValidator`, `server.agent.AgentKey`, `server.validation.ReplayGuard` |
| §6.2 | Local policy over claims, never `nickname` | `server.policy`, `model.PolicyClaimName` |
| §6.3 | WIPs that share an issuer are told apart by a differentiating claim | `model.DifferentiatingClaim`, `server.registration.WipRegistrations` |
| §7 | `invalid_grant`, `invalid_scope`, `invalid_target`; say who must act | `server.token.OAuthError` |
| §8 | `authorization_grant_profiles_supported` with the WAG profile | `server.metadata.AuthorizationServerMetadata` |
| §10 | Cap new agents per registration; `nickname` is display only | `server.agent.AgentDirectory`, `model.Nickname` |

The refined types in `model` make some of these rules impossible to break. For example,
`PolicyClaimName("nickname")` doesn't compile, and a JWK Set URL has to be an `HttpsUrl`.

## Choices beyond the draft

The draft leaves these to the implementation. Each one is configurable or replaceable.

- **Replay:** a reused `jti` is rejected by default, for as long as the WAG would be accepted (`exp`
  plus `clockSkew`). The draft lists this as an open issue.
  `ReplayGuard.disabled` turns it off.
- **Assertion lifetime:** `WorkloadIdentityProvider` issues WAGs that last 60 seconds (`lifetime`).
  The AS refuses a WAG whose `exp − iat` is over 5 minutes (`maxAssertionLifetime`). An access token
  never outlives its WAG, so a 60-second WAG gives a token of at most 60 seconds.
- **Algorithms:** asymmetric only (RS, PS and ES families). Ed25519 is not supported, because
  Nimbus needs Tink for it.
- **RSA key size:** keys under 2048 bits are never used, as RFC 7518 requires. A registration can't
  hold one (`VerificationKeys`), and one in a fetched set is ignored.
- **Keys unreachable:** returns `temporarily_unavailable` (503) rather than `invalid_grant`, with
  `Retry-After: 30` (`retryAfter` in `AuthorizationServerConfig`).
  `WipKeyResolver.http` gives each request 5 seconds (`fetchTimeout`), keeps using keys fetched
  less than an hour ago while the WIP is down (`maxStale`), and waits 30 seconds after a failure
  before asking again (`minRefreshInterval`). Requests that find the keys out of date share one
  fetch.
- **Too many token requests at once:** a token endpoint answers at most 256 at the same time
  (`maxTokenRequests` in `AuthorizationServerConfig`). One more gets `temporarily_unavailable` (503) with
  `Retry-After: 1` at once, instead of waiting in a queue. It is refused before its `jti` is used up, so the
  same WAG can be sent again. A request counts once its signature is verified: callers without a valid WAG, and
  a WIP that is slow to give its keys, can't use up the places. 256 is a starting value, not a measured one: set
  it from a load test, with the size of your connection pool in mind.
- **Where keys are fetched from:** the WIP's metadata names its `jwks_uri`, so a hostile WIP could
  point the fetch at your own network or the cloud's metadata service. Give `WipKeyResolver.http` a
  client that refuses such addresses: on ZIO one built with
  `OutgoingAddressResolver.layer(OutgoingAddresses.PublicOnly)` (see `verifyingClient` above), on
  cats `OutgoingAddressMiddleware(OutgoingAddresses.PublicOnly)(client)`. It looks at what the host
  name resolves to, not at the name. `PrivateNetworksAllowed` lets a WIP be on a private network;
  loopback, link-local and metadata addresses stay refused.
- **Settings:** durations and the allowed algorithms are iron types (`PositiveDuration`,
  `AllowedAlgorithms`), so a negative duration, no algorithm or a shared-secret one such as HS256
  fails when the config is built. A duration of zero is accepted.
- **Logging:** `WipKeyResolver.http` logs failed key fetches (ERROR when no keys are left to use,
  WARN when recent ones still are), weak keys it drops (WARN) and recovery (INFO), with the
  registration and issuer in the log context. The cats module uses the log4cats API and needs a
  `LoggerFactory` in scope; with SLF4J, add `log4cats-slf4j` and
  `given LoggerFactory[IO] = Slf4jFactory.create[IO]`. The ZIO module uses ZIO's own logging, with the
  registration and issuer as annotations.
- **Request ids:** `RequestIdMiddleware` puts an `X-Request-Id` on every response, 404 and 500
  included, and on every line logged for the request, so a caller's report can be matched to the log.
  It keeps the caller's id if it is 1 to 128 letters, digits, `.`, `_` or `-`, and makes one
  otherwise. It also logs each refused (INFO) or failed (WARN, ERROR for an exception) request with
  its method, path and status, never its query, headers or body. It is not applied for you, because it
  should wrap your whole application:

  ```scala
  // cats-effect: build it first, and give its logger factory to the services
  for {
    ids  <- RequestIdMiddleware.make[IO]
    checked = OutgoingAddressMiddleware[IO](OutgoingAddresses.PublicOnly)(client)
    keys <- WipKeyResolver.http[IO](checked)(using summon, ids.loggerFactory)
    ...
  } yield ids(routes.orNotFound)

  // ZIO
  routes @@ RequestIdMiddleware
  ```
- **Token requests:** must be `application/x-www-form-urlencoded`, and a body over 64 KiB is refused
  with 413 (`maxBodyBytes` of `AuthorizationServerRoutes`), before it is read in full if the server
  streams request bodies: http4s does, and zio-http does with `enableRequestStreaming`. Serve the
  routes over TLS: the request and response carry bearer credentials.
- **`error_description`:** characters RFC 6749 doesn't allow there (anything outside printable
  ASCII, and `"` and `\`) are written as `?`, since a description can quote the assertion.
- **`scope` request parameter:** can only narrow the scopes the WAG asserts.
- **No scope at all:** if neither the WAG nor the request has one, `ClaimMappingPolicy` grants every
  scope its rules allow. A `scope` claim that is there but empty is refused.
- **Access token format:** a signed JWT whose `sub` is `<registration>/<agent sub>` (a registration id
  can't contain `/`, so this is never ambiguous), with the
  `wip_iss` and `agent_sub` claims. Supply your own `AccessTokenIssuer` to change this.
  Its `issue` method returns `F[Either[WagError, IssuedAccessToken]]` in Cats Effect and
  `IO[WagError, IssuedAccessToken]` in ZIO. The built-in issuer returns `WagError.Expired`
  when the WAG or configured lifetime leaves no valid JWT interval, even within clock skew.
- **State:** `TokenEndpoint.inMemory` keeps replay and agent records in memory, so they are per
  process and lost on restart. A deployment with more than one node needs a shared `ReplayGuard`
  and `AgentDirectory`, or a WAG could be used once on each node: the ones for PostgreSQL
  (see [Shared storage](#shared-storage)), or your own (e.g. Redis `SET key value NX PX`).

## Not implemented

- WAG issuance over the wire, such as a token exchange endpoint at the WIP. The draft leaves this
  to the Platform; `WorkloadIdentityProvider.issueWag` is what such an endpoint would call.
- Proof of possession (DPoP, mTLS). The draft hasn't chosen a mechanism yet.
- Acting on behalf of a user. The draft rules this out of scope.

[wag]: https://datatracker.ietf.org/doc/html/draft-carleton-workload-authz-grant-02
