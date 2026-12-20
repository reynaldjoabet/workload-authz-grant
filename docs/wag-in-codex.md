# WAG in Codex: a real client

OpenAI's Codex CLI contains client code for the Workload Authorization Grant
([draft-carleton-workload-authz-grant-02][wag]), in the Rust crate
[`codex-rs/workload-identity`][crate]. This page describes what that code does, where it goes
beyond the draft, and what it would take to work with this repository.

It is based on reading the source at commit [`2e1a2a4`][commit] (19 December 2026). Nothing here was
run against OpenAI's servers, and the crate only shows the client side. What the servers check is
not visible in it.

## In short

- The crate does two separate things. **Signing Codex in** to OpenAI uses the JWT bearer grant, but
  not a WAG. **`workload_grant`** is the part that gets WAGs.
- It adds a step the draft doesn't define: [a broker between the platform and the
  partner](#the-extra-step-a-broker).
- It is [strict](#what-codex-checks): WAGs can last at most 60 seconds, failed requests aren't
  retried, and responses can't change where credentials are sent. Codex doesn't verify signatures
  itself; it leaves that to the servers.
- In this commit, only tests call `workload_grant`. The settings for it exist, and a comment there
  mentions a "workload grant command", but that command isn't in the published source.

## The extra step: a broker

In the draft, the platform signs a WAG and the agent presents it directly to the partner's
authorization server (AS). Codex adds a step the draft doesn't define:

1. Codex gets a WAG from OpenAI, addressed to a company's **broker**.
2. It swaps that WAG at the broker for a second one, signed by the broker and addressed to the
   **partner's** AS.

The partner therefore trusts the broker, not OpenAI.

```text
┌─ The draft: one WAG ───────────────────────────────────────────────────────────────────────────┐
│                                                                                                │
│ ┌────────────────────┐              ┌────────────────────┐                                     │
│ │   Platform (WIP)   │     WAG      │     Partner AS     │                                     │
│ │   signs the WAG    │─────────────►│   checks the WAG   │                                     │
│ └────────────────────┘              └──────────┬─────────┘                                     │
│            ▲                                   │                                               │
│            └─────── trusts the platform ───────┘                                               │
│                                                                                                │
└────────────────────────────────────────────────────────────────────────────────────────────────┘
┌─ Codex: two WAGs, with a broker in between ────────────────────────────────────────────────────┐
│                                                                                                │
│ ┌────────────────────┐              ┌────────────────────┐              ┌────────────────────┐ │
│ │    OpenAI (WIP)    │    WAG 1     │   Company broker   │    WAG 2     │     Partner AS     │ │
│ │    signs WAG 1     │─────────────►│    signs WAG 2     │─────────────►│    checks WAG 2    │ │
│ └────────────────────┘              └──────┬─────────────┘              └──────────┬─────────┘ │
│            ▲                               │       ▲                               │           │
│            └──────── trusts OpenAI ────────┘       └────── trusts the broker ──────┘           │
│                                                                                                │
└────────────────────────────────────────────────────────────────────────────────────────────────┘
```

The arrows between boxes show who each WAG is for. Codex carries the WAGs itself: OpenAI, the broker
and the partner don't contact each other to pass them on. [The WAG flow](#the-wag-flow) shows the
actual requests.

## Two flows, one endpoint

Both flows start with a credential the runtime gives the Codex process, and both send it to OpenAI's
token endpoint as a `jwt-bearer` assertion. What they ask for is different:

| | Sign-in (`resolve`, `refresh`) | WAG (`workload_grant`) |
|---|---|---|
| Purpose | Codex calls OpenAI's own services | The workload calls a partner's API |
| Extra parameters | None | `requested_token_type` = `urn:ietf:params:oauth:token-type:wag`, `broker_issuer` |
| Result | OpenAI access token (`Bearer`) | A WAG (`token_type` is `N_A`) |
| Longest lifetime accepted | 1 hour | 60 seconds |
| Cached | In memory, renewed up to 2 minutes before expiry | Never |
| After a temporary failure | Keeps using the current token while it is valid, unless the service has rejected it | Returns the error |

The sign-in flow has the same structure as WAG: an outside issuer signs a JWT, and an AS that trusts
the issuer returns a token. But the JWT is whatever the runtime provides, with no `oauth-wag+jwt`
type required by Codex, and the request names an OpenAI `federation_rule_id`.

## Where the first credential comes from

[How the agent gets its first token](wag-and-token-exchange.md#how-the-agent-gets-its-first-token)
says the Platform provides it at launch. Codex supports two ways:

| Source | Settings | How it is read |
|---|---|---|
| File (default) | `OPENAI_IDENTITY_TOKEN_FILE`, an absolute path | Reopened for every exchange, so the file can be replaced while Codex runs |
| SPIFFE | `OPENAI_IDENTITY_TOKEN_SOURCE=spiffe`, `SPIFFE_ENDPOINT_SOCKET`, `OPENAI_SPIFFE_AUDIENCE`, optionally `OPENAI_SPIFFE_ID` | A JWT-SVID, requested from the local Unix socket for every exchange |

Both also need `OPENAI_FEDERATION_RULE_ID`. A Kubernetes projected service account token fits the
file source, since the kubelet updates the mounted file.

If SPIFFE returns several identities, Codex reports an error and asks for an explicit
`OPENAI_SPIFFE_ID`. It doesn't pick one.

## The WAG flow

The code does steps 1 and 2 and returns only the second WAG, as `{"assertion": "..."}`. Step 3 is
left to the caller. It is shown here as the draft defines it.

```text
┌──────────────────┐      ┌──────────────────┐      ┌──────────────────┐      ┌──────────────────┐
│  Codex process   │      │   OpenAI token   │      │    Enterprise    │      │     Partner      │
│  (the workload)  │      │ endpoint (WIP 1) │      │  broker (WIP 2)  │      │        AS        │
└────────┬─────────┘      └────────┬─────────┘      └────────┬─────────┘      └────────┬─────────┘
         │                         │                         │                         │
══ 1. Runtime credential to platform WAG (Codex) ═════════════════════════════════════════════════
         │                         │                         │                         │
         │ grant_type=jwt-bearer   │                         │                         │
         │ assertion=<file token   │                         │                         │
         │   or JWT-SVID>          │                         │                         │
         │ federation_rule_id=..   │                         │                         │
         │ requested_token_type=   │                         │                         │
         │   urn:...:wag           │                         │                         │
         │ broker_issuer=<broker>  │                         │                         │
         │────────────────────────►│                         │                         │
         │ platform WAG:           │                         │                         │
         │ iss=<platform>          │                         │                         │
         │ aud=<broker>            │                         │                         │
         │ at most 60 seconds      │                         │                         │
         │◄────────────────────────│                         │                         │
         │                         │                         │                         │
══ 2. Platform WAG to enterprise WAG (Codex) ═════════════════════════════════════════════════════
         │                         │                         │                         │
         │                         │ grant_type=             │                         │
         │                         │   token-exchange        │                         │
         │                         │ subject_token=          │                         │
         │                         │   <platform WAG>        │                         │
         │                         │ subject_token_type=     │                         │
         │                         │   urn:...:wag           │                         │
         │                         │ requested_token_type=   │                         │
         │                         │   urn:...:wag           │                         │
         │                         │ audience=<partner>      │                         │
         │─────────────────────────┼────────────────────────►│                         │
         │                         │ enterprise WAG:         │                         │
         │                         │ iss=<broker>            │                         │
         │                         │ aud=<partner>           │                         │
         │                         │ platform_iss=           │                         │
         │                         │   <platform>            │                         │
         │◄────────────────────────┼─────────────────────────│                         │
         │                         │                         │                         │
══ 3. Enterprise WAG to access token (whoever called the function) ═══════════════════════════════
         │                         │                         │                         │
         │                         │                         │ grant_type=jwt-bearer   │
         │                         │                         │ assertion=              │
         │                         │                         │   <enterprise WAG>      │
         │─────────────────────────┼─────────────────────────┼────────────────────────►│
         │                         │                         │ access token            │
         │◄────────────────────────┼─────────────────────────┼─────────────────────────│
         │                         │                         │                         │
```

In the draft's terms, both OpenAI and the broker act as a Workload Identity Provider (WIP): each one
signs a WAG. The broker is also the audience of the first WAG, a place the draft gives to an AS.

### Why a broker

The source doesn't explain this. These are the likely benefits:

- **Less for the partner to trust.** It registers one issuer, the company's broker, whichever
  platforms the company's agents run on.
- **The company decides.** The first WAG carries no permissions: Codex rejects it if it has a
  `scope` or `resource`. A comment says the broker determines them.
- **The company's own names.** The broker can give the agent a different `sub`. In the tests, `job`
  becomes `spiffe://enterprise.example/job`. Codex doesn't compare the two.

The cost is one more signing service to run and protect. Anyone who controls the broker can act as
any of the company's agents at every partner that trusts it.

### The two WAGs

Decoded, with made-up values. The first is for the broker:

```json
{ "typ": "oauth-wag+jwt", "alg": "ES256", "kid": "platform-key-1" }
.
{
  "iss": "https://platform.example",
  "sub": "job-42",
  "aud": "https://broker.example",
  "iat": 1785271680,
  "exp": 1785271740,
  "jti": "2f6c1d0e-7a41-4b0c-9d55-0c1e8a7b3f21"
}
```

The second is for the partner's AS:

```json
{ "typ": "oauth-wag+jwt", "alg": "ES256", "kid": "broker-key-1" }
.
{
  "iss": "https://broker.example",
  "sub": "spiffe://enterprise.example/job-42",
  "aud": "https://partner.example",
  "iat": 1785271681,
  "exp": 1785271740,
  "jti": "b3a90c57-5e0d-4c8f-8f0a-6d2b7e94c1a8",
  "scope": "builds:read",
  "platform_iss": "https://platform.example"
}
```

`platform_iss` is not in the draft. It records which platform vouched for the agent before the broker
did. The draft allows extra claims, so the second token is still an ordinary WAG.

## What Codex checks

Codex is strict about the WAGs it gets: they can last at most 60 seconds, failed requests aren't
retried, and responses can't change where credentials are sent.

It **doesn't verify either signature**, though. It leaves that to the servers: the broker and the
partner's AS each verify the WAG they receive, and Codex relies on HTTPS to know who sent each
response. The checks below make sure each response is the one Codex asked for.

| Check | First WAG (from OpenAI) | Second WAG (from the broker) |
|---|---|---|
| `typ` | `oauth-wag+jwt`, with or without `application/` | Same |
| `alg` | ES256, RS256 or PS256 | Same |
| `iss` | The configured `platform_issuer` | The first WAG's `aud` |
| `aud` | The configured `broker_issuer` | The configured `partner_issuer` |
| Lifetime (`exp` − `iat`) | At most 60 seconds | Same, and not past the first WAG's `exp` |
| `iat` | At most 5 seconds in the future | Same |
| `jti` | Present | Present, and different from the first |
| `scope` | Must be absent | Optional, but not blank |
| `platform_iss` | Not checked | The first WAG's `iss` |
| Refresh or ID token in the response | Rejected | Rejected |

Some choices worth copying in any client that handles WAGs:

- **Responses never choose where a credential goes.** The broker's address and the partner's issuer
  come from settings. A response may repeat them, but a different value is an error.
- **No redirects**, which could carry a credential to another server.
- **One attempt.** A failed request isn't repeated, and there is no fallback to another credential.
- **Nothing secret in logs or errors.** WAGs print as `[redacted]`, and a rejected request reports
  only its HTTP status.
- **Access can be withdrawn midway.** Both requests need a permit from a managed network policy. If
  the broker's permit is revoked, requests in progress stop.

### Settings

Each route is an entry in Codex's managed requirements, which administrators control. This example is
from the [test data][config]:

```toml
[[workload_grants]]
connection_id = "ci-read"
federation_rule_id = "rule-1"
workspace_id = "workspace-1"
wif_token_endpoint = "https://auth.example/token"
platform_issuer = "https://platform.example"
broker_issuer = "https://broker.example"
broker_token_endpoint = "https://broker.example/token"
partner_issuer = "https://partner.example"
```

A higher-priority list replaces a lower one completely, so `workload_grants = []` turns off every
route below it.

## Compared with the draft

| Step | Draft -02 | Codex |
|---|---|---|
| Getting a WAG from the platform | Out of scope. Token exchange is given as an example. | `jwt-bearer` with `requested_token_type`, so not RFC 8693 token exchange |
| Swapping one WAG for another | Not defined | RFC 8693 token exchange, with the WAG type as both `subject_token_type` and `requested_token_type` |
| Using a WAG at the AS | `jwt-bearer` with `assertion` | Left to the caller |
| Lifetime | SHOULD be short | At most 60 seconds |
| Delegation chain | Not defined | `platform_iss`, one level only |

In the first two rows, Codex uses the WAG token type URI the way the draft intends: to name the kind
of token. The requests around it are OpenAI's own design. Another WIP or broker would have to support
the same parameters.

Elsewhere, Codex does use plain token exchange to sign in. Its
[`responses-api-proxy`][proxy] sends a GitHub Actions OIDC token as `subject_token` and gets an OpenAI
access token. No WAG is involved.

## Working with this repository

This comes from comparing the two codebases. It hasn't been tested end to end.

**As the partner's AS, this library should accept the second WAG** with no code changes:

- Register the **broker** as the WIP, not OpenAI: `WipRegistration` with the broker's issuer id and
  keys.
- The three algorithms Codex accepts are all allowed by default, and 60 seconds is under
  `maxAssertionLifetime` (5 minutes by default).
- Codex requests new WAGs on every call, so rejecting a reused `jti` (`ReplayGuard`) suits it.
- A policy can read `platform_iss` like any other claim, for example to allow only agents from one
  platform. It is only as reliable as the broker that wrote it.

**As the platform or broker, `WorkloadIdentityProvider` needs some care:**

- Its default lifetime is 60 seconds, the longest Codex accepts. Don't set `lifetime` any higher.
- A broker has to add `platform_iss`, which it can pass to `issueWag` in `claims`.
- A broker's WAG must not outlive the one it received. Pass that WAG's `exp` to `issueWag` as
  `notAfter`: the new WAG expires then, or after `lifetime` if that is sooner.
- Neither token endpoint is implemented here. `TokenEndpoint` issues access tokens, not WAGs, and
  rejects the `token-exchange` grant.

## Where to look in the source

| File | What it has |
|---|---|
| [`exchange/grant.rs`][grant] | `workload_grant`: both WAG requests and all the checks |
| [`exchange/grant_tests.rs`][grant-tests] | The exact parameters of both requests, and each response that must be rejected |
| [`exchange.rs`][exchange] | The sign-in flow: request, caching and renewal |
| [`assertion.rs`][assertion], [`spiffe.rs`][spiffe] | Reading the first credential |
| [`login/src/auth/workload_identity.rs`][login] | The environment variables and OpenAI's token endpoint URL |

[wag]: https://datatracker.ietf.org/doc/html/draft-carleton-workload-authz-grant-02
[commit]: https://github.com/openai/codex/commit/2e1a2a4a4f481758a18e10de06948913cf57e134
[crate]: https://github.com/openai/codex/tree/2e1a2a4a4f481758a18e10de06948913cf57e134/codex-rs/workload-identity
[grant]: https://github.com/openai/codex/blob/2e1a2a4a4f481758a18e10de06948913cf57e134/codex-rs/workload-identity/src/exchange/grant.rs
[grant-tests]: https://github.com/openai/codex/blob/2e1a2a4a4f481758a18e10de06948913cf57e134/codex-rs/workload-identity/src/exchange/grant_tests.rs
[exchange]: https://github.com/openai/codex/blob/2e1a2a4a4f481758a18e10de06948913cf57e134/codex-rs/workload-identity/src/exchange.rs
[assertion]: https://github.com/openai/codex/blob/2e1a2a4a4f481758a18e10de06948913cf57e134/codex-rs/workload-identity/src/assertion.rs
[spiffe]: https://github.com/openai/codex/blob/2e1a2a4a4f481758a18e10de06948913cf57e134/codex-rs/workload-identity/src/spiffe.rs
[login]: https://github.com/openai/codex/blob/2e1a2a4a4f481758a18e10de06948913cf57e134/codex-rs/login/src/auth/workload_identity.rs
[config]: https://github.com/openai/codex/blob/2e1a2a4a4f481758a18e10de06948913cf57e134/codex-rs/config/src/test_support.rs
[proxy]: https://github.com/openai/codex/tree/2e1a2a4a4f481758a18e10de06948913cf57e134/codex-rs/responses-api-proxy
