# WAG in agentgateway: a gateway as the client

[agentgateway][repo] can use the Workload Authorization Grant
([draft-carleton-workload-authz-grant-02][wag]) for the workloads behind it. An agent or other
workload can then call a third-party API **as itself**, with no shared API key and no OAuth client
per agent at that API.

This page is adapted from agentgateway's own [WAG examples][examples] and checked against its source
at commit [`e561e52`][commit] (19 December 2026). The section on
[working with this repository](#working-with-this-repository) isn't from there. Nothing here was run.

For the reasoning behind the feature, read the [announcement post][post] (16 December 2026). It says
WAG support will be in agentgateway 1.9, and is in the nightly builds until then.

## In short

- The gateway never signs a WAG. It [gets one from the platform](#the-workload-sends-its-own-credential)
  in exchange for the workload's own credential, or [presents one the workload already
  has](#the-workload-sends-a-wag).
- In the first mode the workload needs no WAG support at all. It sends its usual credential, and the
  gateway does the rest.
- The authorization server (AS) registers the platform's Workload Identity Provider (WIP) once.
  Neither the gateway nor any agent needs a client registration there.
- The gateway caches the access token, not the WAG. Each WAG is presented once.

## Compared with Cross App Access

agentgateway also supports [Cross App Access][xaa], which uses the ID-JAG grant. ID-JAG moves a
**user's** identity across a trust boundary. WAG moves a **workload's**: the agent acts on its own
behalf, and no user is involved.

| | ID-JAG (Cross App Access) | WAG |
|---|---|---|
| Acts for | A user | The workload itself |
| Grant signed by | The user's enterprise IdP | The platform's WIP |
| Grant `typ` | `oauth-id-jag+jwt` | `oauth-wag+jwt` |
| Client authentication at the AS | SHOULD be required, unless the ID-JAG is sender-constrained (ID-JAG section 4.4) | Optional; the AS must not require a registration per agent (WAG section 5) |
| Trust setup at the AS | Client registration plus IdP trust | One WIP registration, nothing per agent |
| Where the gateway sends `resource` | The IdP | The AS |
| AS metadata | | `authorization_grant_profiles_supported` contains `urn:ietf:params:oauth:grant-profile:wag` |

## The workload sends its own credential

The workload sends a credential it already has, such as a Kubernetes service account token or a
SPIFFE JWT-SVID. The `backendAuth.workloadAuthorizationGrant` policy makes two requests with it:

1. **At the platform's WIP**, it exchanges the credential for a WAG (RFC 8693 token exchange).
2. **At the API's AS**, it presents the WAG and gets an access token (RFC 7523 `jwt-bearer`).

These are [the two hops](wag-and-token-exchange.md#the-two-hops), made by the gateway instead of the
agent.

![Animation: the agent sends its Kubernetes service account token to agentgateway. The gateway exchanges it for a WAG at the Workload Identity Provider, presents the WAG to the SaaS authorization server, and calls the API with the access token it gets back.](images/agentgateway-wag-flow.gif)

*From agentgateway's [announcement post][post], by Christian Posta
([Apache-2.0](https://github.com/agentgateway/website)). "SA token" is the agent's Kubernetes service
account token.*

The same flow, with the parameters of each request:

```text
┌──────────────┐   ┌──────────────┐          ┌──────────────┐        ┌──────────────┐    ┌─────────┐
│   Workload   │   │ agentgateway │          │   Platform   │        │   Resource   │    │   API   │
│              │   │              │          │     WIP      │        │      AS      │    │         │
└───────┬──────┘   └───────┬──────┘          └───────┬──────┘        └───────┬──────┘    └────┬────┘
        │                  │                         │                       │                │
══ 1. The workload calls the API through the gateway ══════════════════════════════════════════════
        │                  │                         │                       │                │
        │ Bearer           │                         │                       │                │
        │ <credential>     │                         │                       │                │
        │─────────────────►│                         │                       │                │
        │                  │                         │                       │                │
══ 2. Credential to WAG (RFC 8693) ════════════════════════════════════════════════════════════════
        │                  │                         │                       │                │
        │                  │ grant_type=             │                       │                │
        │                  │   token-exchange        │                       │                │
        │                  │ subject_token=          │                       │                │
        │                  │   <credential>          │                       │                │
        │                  │ requested_token_type=   │                       │                │
        │                  │   urn:...:wag           │                       │                │
        │                  │ audience=<AS issuer>    │                       │                │
        │                  │ scope=tickets:read      │                       │                │
        │                  │────────────────────────►│                       │                │
        │                  │ WAG: aud=<AS issuer>    │                       │                │
        │                  │◄────────────────────────│                       │                │
        │                  │                         │                       │                │
══ 3. WAG to access token (RFC 7523) ══════════════════════════════════════════════════════════════
        │                  │                         │                       │                │
        │                  │                         │ grant_type=jwt-bearer │                │
        │                  │                         │ assertion=<WAG>       │                │
        │                  │                         │ resource=<API>        │                │
        │                  │─────────────────────────┼──────────────────────►│                │
        │                  │                         │ access token          │                │
        │                  │◄────────────────────────┼───────────────────────│                │
        │                  │                         │                       │                │
══ 4. The API call ════════════════════════════════════════════════════════════════════════════════
        │                  │                         │                       │                │
        │                  │                         │                       │ Bearer         │
        │                  │                         │                       │ <access token> │
        │                  │─────────────────────────┼───────────────────────┼───────────────►│
        │                  │                         │                       │ response       │
        │                  │◄────────────────────────┼───────────────────────┼────────────────│
        │ response         │                         │                       │                │
        │◄─────────────────│                         │                       │                │
        │                  │                         │                       │                │
```

The access token replaces the workload's credential on the request to the API. The API never sees
the credential, and the workload never sees the access token.

### Configuration

```yaml
backendAuth:
  workloadAuthorizationGrant:
    workloadIdentityProvider:
      host: https://wip.platform.example/token
      # clientAuth:  optional, if the WIP authenticates the gateway
    authorizationServer:
      host: https://as.saas.example/token
      # clientAuth:  optional, if the AS authenticates the gateway
    audience: https://as.saas.example   # the AS issuer; the WIP binds the WAG to it (aud)
    resources:
    - https://api.saas.example          # RFC 8707 resource, sent to the AS; the access token's audience
    scopes: [tickets:read]              # optional; asserted in the WAG's scope claim
    # accessTokenScopes: optional; scopes for the access token request, which sends none by default
    # subjectToken:      defaults to a JWT read from the Authorization Bearer header
```

- **Scopes.** `scopes` goes to the WIP, which asserts them in the WAG's `scope` claim. The AS grants
  all or some of them (WAG section 5.1), so the access token request sends no `scope` unless
  `accessTokenScopes` is set. If both are set, the gateway warns at load time when
  `accessTokenScopes` asks for anything outside `scopes`. Cross App Access is different: its access
  token request sends `scopes` by default.
- **Client authentication at the AS is off by default**, because the AS identifies the workload from
  the grant. Set `authorizationServer.clientAuth` if the AS also authenticates the gateway. The
  draft lists "the Platform authenticating as a client" as a possible hardening (section 9).
  Credentials configured for one endpoint are never sent to the other.
- **The access token is cached**, keyed on the workload's credential. The gateway stops using it 15
  seconds before it expires, or before the credential does if that is sooner. It can only read the
  credential's expiry if the credential is a JWT.

### When a request is rejected

The gateway doesn't pass the WIP's or AS's error on to the workload. It logs the reason in
`agentgateway::http::auth::oauth`, at debug level for `4xx` responses, and returns only a status:

| What happened | Gateway returns | Why |
|---|---|---|
| No credential in the request | `400` | Nothing to exchange |
| The credential is an expired JWT | `401` | Checked before any exchange, so the workload knows to refresh it |
| The WIP answers `4xx` | `400` | The caller's credential is bad |
| The AS answers `4xx` | `502` | The credential was accepted, so the problem is on the gateway's side |
| Either answers `401` or `403` | `500` | Read as a rejection of the gateway's own client credentials |
| Either answers `5xx` or can't be reached | `502` | The service failed |

The `401`/`403` row takes priority over the two `4xx` rows. A WIP that answers `401` for a bad
workload credential therefore causes a `500`, not a `400`.

## The workload sends a WAG

If the workload already has a WAG for the AS, the gateway only has to present it. The general
`oauthTokenExchange` policy does that with the `jwt-bearer` grant:

```yaml
backendAuth:
  oauthTokenExchange:
    host: https://as.saas.example/token
    grantType: jwtBearer                # the WAG from the Authorization header is the assertion
    resources: [https://api.saas.example]
    scopes: [tickets:read]
```

**The gateway doesn't verify the WAG.** Its `aud` is the AS, not the gateway, so the gateway passes
it on and the AS verifies it. A `4xx` from the AS becomes `400` here, because the WAG is the
caller's own credential. The other rows of the table above still apply. The [relay example][relay]
explains the reasoning and the limits.

| | Sends its own credential | Sends a WAG |
|---|---|---|
| Who gets the WAG | The gateway | The workload |
| Policy | `workloadAuthorizationGrant` | `oauthTokenExchange` with `grantType: jwtBearer` |
| The workload must know the AS | No | Yes, to ask for a WAG addressed to it |
| Cache key | The credential, which stays the same between requests | The WAG, so a new WAG means a new exchange |
| When the AS answers `4xx` (not `401` or `403`) | `502` | `400` |

Some hosted agent platforms, such as Claude Managed Agents, present their WAGs to the AS themselves.
There is no gateway step to configure for those.

## Try it

Both examples run locally and need no external accounts:

| Example | What it shows |
|---|---|
| [`local/`][local] | **Start here.** The workload sends its own credential: the success path, caching and the rejections. It includes a local WIP, and an AS and API built on [`@agentregistrar/wag`][ts-wag], an independent open-source WAG implementation. |
| [`relay/`][relay] | The workload already holds a WAG. It uses the services from `local/`. |

## Working with this repository

This comes from comparing the two codebases. It hasn't been tested end to end.

**As the AS, this library should accept the gateway's requests** with no code changes. It needs no
client authentication, reads `resource`, and takes scopes from the WAG when the request has none.
Some details have to match:

- **`audience`** must be `AuthorizationServerConfig.issuer`. The token endpoint URL also works by
  default (`acceptTokenEndpointAsAudience`).
- **`resources`** may hold only one entry. `TokenRequest` answers `invalid_target` if `resource`
  appears more than once.
- **The resource must match exactly.** `ClaimMappingPolicy` compares it as a string, so
  `https://api.saas.example` and `https://api.saas.example/` are different. The
  [README example](../README.md#example) uses the one with the slash.
- **Set `scopes`.** If the WAG has no `scope` claim and the request has no `scope` parameter,
  `ClaimMappingPolicy` grants every scope its rules allow.
- **Issuers must be `https`.** `IssuerId` and `HttpsUrl` refuse `http://localhost:8702`, so this
  library can't replace the AS in `local/` without TLS.

Three behaviors to expect:

- **Access tokens are short.** `JwtAccessTokenIssuer` never lets one outlive its WAG. With a
  60-second WAG, as in `local/`, the gateway reuses a token for about 45 seconds. A token that lasts
  15 seconds or less is never cached, so every request would cost two exchanges.
- **A WAG works once.** `ReplayGuard` rejects a reused `jti`. That suits the first mode. In the
  second, a workload that sends the same WAG again gets `400` once the gateway no longer has the
  access token cached, for example after a restart or on another replica.
- **The workload never sees who must act.** `OAuthError` says whether the AS administrator or the
  Platform has to fix a problem, but that only reaches the gateway's log. Look there first.

**As the WIP, `WorkloadIdentityProvider` is only part of what the gateway needs.** It has no token
exchange endpoint. One would have to verify the `subject_token`, call `issueWag` with the requested
`audience` and `scope`, and return the WAG as `access_token` with
`issued_token_type=urn:ietf:params:oauth:token-type:wag` and `token_type=N_A`. The gateway refuses a
response where either is missing or different. For a bad `subject_token`, answer `400`
`invalid_grant` rather than `401`, for the reason [above](#when-a-request-is-rejected).

## Where to look in the source

| File | What it has |
|---|---|
| [`workload_authorization_grant.rs`][src-wag] | The `workloadAuthorizationGrant` settings |
| [`grant.rs`][src-grant] | How WAG differs from ID-JAG: where `resource` and `scope` go |
| [`transport.rs`][src-transport] | Both token requests, the response checks and the error mapping |
| [`cache.rs`][src-cache] | The cache key and expiry |

## References

The draft is still changing, so check each source's date. Last checked on 19 December 2026.

### The specification

- **[draft-carleton-workload-authz-grant-02][wag]** (2 November 2026). The version this library
  follows.
- **[The draft's GitHub repository][draft-repo]**. The editor's copy, the open issues, and a decision
  log with the alternatives the authors considered.

### Articles

- **[Agentgateway supports the Workload Authorization Grant (WAG)][post]**, Christian
  Posta, 16 December 2026. What WAG is, how it compares with ID-JAG, and how to configure it in
  agentgateway.
  - It argues for doing the exchange in a gateway: an agent can be tricked by prompt injection, so it
    shouldn't hold the API's access token.
  - It is open about the gaps: no proof of possession, few authorization servers that accept WAGs,
    and few Workload Identity Providers you can run yourself.
  - This page goes further on [error statuses](#when-a-request-is-rejected) and
    [caching](#configuration), which the post simplifies.
- **[The Workload Authorization Grant: Cross App Access for Agents Without Users][parecki-post]**,
  Aaron Parecki, 8 December 2026. A short introduction by one of the draft's authors. It explains why
  bot accounts and a client per agent don't scale, and says the draft is in the adoption call in the
  IETF's WIMSE working group.

### Claude Managed Agents

Anthropic's WAG support, in beta:

- **[Workload authorization grants][claude-wag]**. The customer's side: giving an agent a WAG
  credential for an MCP server.
- **[Accept workload authorization grants][claude-accept]**. The authorization server's side, which is
  the part this library implements. It lists the checks to make on each grant and shows a decoded
  grant with all its claims.

### Other implementations

- **[`@agentregistrar/wag`][ts-wag]**. An open-source TypeScript library. agentgateway's examples use
  it for their authorization server and API.
- **[agentgateway's WAG examples][examples]**. Two demos that run locally.
- **[Codex's `workload-identity` crate][codex]**. See [WAG in Codex](wag-in-codex.md).

### Related specifications

- [RFC 7523][rfc7523]: the `jwt-bearer` grant that presents a WAG.
- [RFC 8693][rfc8693]: token exchange, one way to get a WAG. See
  [WAG and token exchange](wag-and-token-exchange.md).
- [RFC 8707][rfc8707]: the `resource` parameter.
- [RFC 8414][rfc8414]: authorization server metadata.
- [ID-JAG][idjag]: the equivalent grant for a user's identity.

[repo]: https://github.com/agentgateway/agentgateway
[post]: https://agentgateway.dev/blog/2026-12-16-workload-authorization-grant-agentgateway/
[wag]: https://datatracker.ietf.org/doc/html/draft-carleton-workload-authz-grant-02
[commit]: https://github.com/agentgateway/agentgateway/commit/e561e52068c83384fc34d84a3bb91e897d550599
[examples]: https://github.com/agentgateway/agentgateway/tree/e561e52068c83384fc34d84a3bb91e897d550599/examples/traffic-workload-authz-grant
[local]: https://github.com/agentgateway/agentgateway/tree/e561e52068c83384fc34d84a3bb91e897d550599/examples/traffic-workload-authz-grant/local
[relay]: https://github.com/agentgateway/agentgateway/tree/e561e52068c83384fc34d84a3bb91e897d550599/examples/traffic-workload-authz-grant/relay
[xaa]: https://github.com/agentgateway/agentgateway/tree/e561e52068c83384fc34d84a3bb91e897d550599/examples/traffic-cross-app-access
[ts-wag]: https://github.com/agentregistrar/wag
[src-wag]: https://github.com/agentgateway/agentgateway/blob/e561e52068c83384fc34d84a3bb91e897d550599/crates/agentgateway/src/http/auth/oauth/workload_authorization_grant.rs
[src-grant]: https://github.com/agentgateway/agentgateway/blob/e561e52068c83384fc34d84a3bb91e897d550599/crates/agentgateway/src/http/auth/oauth/grant.rs
[src-transport]: https://github.com/agentgateway/agentgateway/blob/e561e52068c83384fc34d84a3bb91e897d550599/crates/agentgateway/src/http/auth/oauth/transport.rs
[src-cache]: https://github.com/agentgateway/agentgateway/blob/e561e52068c83384fc34d84a3bb91e897d550599/crates/agentgateway/src/http/auth/oauth/cache.rs
[draft-repo]: https://github.com/pcarleton/draft-carleton-workload-authz-grant
[parecki-post]: https://aaronparecki.com/2026/12/08/12/workload-authorization-grant
[claude-wag]: https://platform.claude.com/docs/en/managed-agents/workload-authorization-grants
[claude-accept]: https://platform.claude.com/docs/en/managed-agents/accept-workload-authorization-grants
[codex]: https://github.com/openai/codex/tree/main/codex-rs/workload-identity
[rfc7523]: https://www.rfc-editor.org/rfc/rfc7523
[rfc8693]: https://www.rfc-editor.org/rfc/rfc8693
[rfc8707]: https://www.rfc-editor.org/rfc/rfc8707
[rfc8414]: https://www.rfc-editor.org/rfc/rfc8414
[idjag]: https://datatracker.ietf.org/doc/draft-ietf-oauth-identity-assertion-authz-grant/
