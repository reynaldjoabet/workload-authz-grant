# WAG and OAuth 2.0 Token Exchange (RFC 8693)

How the Workload Authorization Grant ([draft-carleton-workload-authz-grant-02][wag]) relates to
OAuth 2.0 Token Exchange ([RFC 8693][rfc8693]). It covers what each one is for, where they meet,
and where they could be combined.

Some sections here go beyond what either document specifies. Those sections say so.

## In short

They do different jobs, and they fit together:

- **Token exchange** is a *generic* protocol: "here is a token (and optionally an actor's token);
  give me a different token". It runs at any authorization server that already trusts the input
  token, and it can turn anything into anything.
- **WAG** is *one specific assertion*, a JWT that a Platform's Workload Identity Provider (WIP)
  signs to name one agent. It is presented with the **RFC 7523 JWT bearer grant**, not with token
  exchange, at a third-party authorization server that trusts the WIP once.

They meet in one place. Token exchange is a natural way for an agent to **get** a WAG from its own
WIP. The draft gives this as its example: such a WIP would use the WAG token type URI
`urn:ietf:params:oauth:token-type:wag` as `requested_token_type` and `issued_token_type`. The agent
then **uses** the WAG with `jwt-bearer` at the other authorization server.

## Side by side

| | Token exchange (RFC 8693) | WAG (draft -02) |
|---|---|---|
| Status | Standards Track RFC (2020) | Individual Internet-Draft, intended Informational |
| Grant type | `urn:ietf:params:oauth:grant-type:token-exchange` | `urn:ietf:params:oauth:grant-type:jwt-bearer` (RFC 7523) |
| What the client sends | `subject_token` + `subject_token_type`, optionally `actor_token` + `actor_token_type`, `requested_token_type`, `audience`, `resource`, `scope` | `assertion` = the WAG, `resource` (RECOMMENDED) |
| What comes back | `access_token` (the issued token, whatever its kind), `issued_token_type` (REQUIRED), `token_type` (`N_A` when it is not an access token) | An ordinary access token. Never a refresh token. |
| Input token formats | Any: access token, ID token, SAML, JWT or your own URI | Exactly one: a JWT with `typ: oauth-wag+jwt` |
| Trust model | Left to the AS: it must already be able to validate the subject token | Defined: the AS registers the WIP's issuer id and keys once. Keys only come from that registration. |
| Who the subject is | Whoever the subject token names: a user, a service, ... | The agent, by `sub` = Agent Identifier, unique within the WIP |
| Acting for someone else | Built in: `actor_token`, and the `act` and `may_act` claims (sections 4.1 and 4.4) | Out of scope: the agent acts for itself. The draft says it is meant to compose with delegation mechanisms in which the workload is the actor. |
| Client authentication | Not required by the RFC; up to the AS | MAY be absent. The AS MUST NOT require a client registration per agent. |
| Where it runs in a WAG deployment | At the WIP, to issue WAGs (optional) | At the third-party AS, to issue access tokens |

## The two hops

The draft says how the agent gets its WAG is "out of scope", and gives token exchange only as an
example. The first hop below follows that example. What the agent sends as `subject_token` is up
to the Platform, for example the credential it gives every workload it runs. Setting `audience` to
the AS issuer id, so that the WIP knows what to put in `aud`, is our illustration and not something
the draft says.

```text
┌──────────────────┐      ┌──────────────────┐      ┌──────────────────┐      ┌──────────────────┐
│      Agent       │      │Workload Identity │      │  Authorization   │      │     Resource     │
│  (the workload)  │      │  Provider (WIP)  │      │   Server (AS)    │      │   Server (RS)    │
└─────────┬────────┘      └─────────┬────────┘      └─────────┬────────┘      └─────────┬────────┘
          │                         │                         │                         │
══ Hop 1: RFC 8693 token exchange at the WIP (the draft's example) ═══════════════════════════════
          │                         │                         │                         │
          │ POST /token             │                         │                         │
          │ grant_type=urn:...:     │                         │                         │
          │   token-exchange        │                         │                         │
          │ subject_token=<the      │                         │                         │
          │   agent's platform      │                         │                         │
          │   credential>           │                         │                         │
          │ subject_token_type=..   │                         │                         │
          │ requested_token_type=   │                         │                         │
          │   urn:...:wag           │                         │                         │
          │ audience=<AS issuer>    │                         │                         │
          │────────────────────────►│                         │                         │
          │ access_token=<WAG>      │                         │                         │
          │ issued_token_type=      │                         │                         │
          │   urn:...:wag           │                         │                         │
          │ token_type=N_A          │                         │                         │
          │◄────────────────────────│                         │                         │
          │                         │                         │                         │
══ Hop 2: RFC 7523 JWT bearer grant at the AS (what the draft defines) ═══════════════════════════
          │                         │                         │                         │
          │                         │ POST /token             │                         │
          │                         │ grant_type=urn:...:     │                         │
          │                         │   jwt-bearer            │                         │
          │                         │ assertion=<WAG>         │                         │
          │                         │ resource=<RS URI>       │                         │
          │─────────────────────────┼────────────────────────►│                         │
          │                         │ access_token,           │                         │
          │                         │ no refresh token        │                         │
          │◄────────────────────────┼─────────────────────────│                         │
          │                         │                         │                         │
          │                         │                         │ API request with        │
          │                         │                         │ the access token        │
          │─────────────────────────┼─────────────────────────┼────────────────────────►│
          │                         │                         │                         │
```

Why two hops rather than one:

- The **WIP** knows the agent: it created it and gave it its identity. It is the right party to
  *assert* who the agent is. Token exchange is a good fit because the Platform is turning a
  credential it issued into a token of a different type.
- The **third-party AS** doesn't know the agent and shouldn't have to. It only knows the WIP,
  through one registration. The JWT bearer grant fits because the AS only needs to check one
  signed assertion against a trusted issuer, as RFC 7523 defines.

ID-JAG ([draft-ietf-oauth-identity-assertion-authz-grant][idjag]), which the WAG draft borrows
from, has the same shape for users. The client uses token exchange at the enterprise IdP to get an
ID-JAG, then presents it with `jwt-bearer` at the resource's AS. WAG reuses ID-JAG's `aud`,
`scope` and `tenant` claim rules and its `authorization_grant_profiles_supported` metadata.

## What the WAG token type is for

The draft registers a token type URI for WAGs and mentions token exchange only as an example of
where it is used. Section 5 says:

> Where a token type identifier is needed for a Workload Authorization Grant, the value
> `urn:ietf:params:oauth:token-type:wag` (Section 11.2) is used; for example, a Workload
> Identity Provider that issues Workload Authorization Grants by token exchange [RFC8693] would use
> it as `requested_token_type` and `issued_token_type`. How an Agent obtains a Workload
> Authorization Grant is otherwise out of scope.

So token exchange isn't required. But if a WIP uses it to issue WAGs, this is the name to use. It is
a standard name for "this kind of token", and it appears twice in an exchange with the WIP:

```text
Agent ──► WIP   requested_token_type = urn:ietf:params:oauth:token-type:wag
                "give me a WAG"

WIP ──► Agent   issued_token_type    = urn:ietf:params:oauth:token-type:wag
                "this is a WAG"
```

The draft doesn't say why it was added. A likely reason is that a WIP may issue several kinds of
token, and the generic `urn:ietf:params:oauth:token-type:jwt` only says "some JWT". Without a shared
name, each Platform would invent its own, and client code wouldn't work across them.

It is easy to confuse with three other identifiers:

| Identifier | Where it is used | Needed for WAG? |
|---|---|---|
| `urn:ietf:params:oauth:token-type:wag` | Token exchange parameters, when getting a WAG | Only where a token type is needed |
| `oauth-wag+jwt` | The `typ` header inside the WAG | Yes, and the AS checks it |
| `urn:ietf:params:oauth:grant-type:jwt-bearer` | `grant_type` in the request that sends the WAG to the AS | Yes |
| `urn:ietf:params:oauth:grant-profile:wag` | AS metadata (`authorization_grant_profiles_supported`) | Only to advertise support |

The token type URI appears neither inside the WAG nor in the `jwt-bearer` request. An agent that is
handed its WAG at launch never uses it.

## How the agent gets its first token

Hop 1 needs a `subject_token`, so where does that one come from? **The Platform provides it when it
launches the agent.** The agent never has to log in for it, because whatever started the agent
already knows which one it is. The chain starts with the Platform's control over the runtime, not
with another token.

The draft leaves this step out of scope. In practice it looks like this:

1. The Platform starts the agent, so it knows which agent this is.
2. It makes a short-lived credential available to that agent only, for example in a mounted file or
   on a local socket.
3. The agent sends that credential to the WIP as `subject_token` and gets a WAG (hop 1).
4. The agent sends the WAG to the AS as `assertion` and gets an access token (hop 2).

Common forms of the first credential:

| Platform | First credential | Why it can be trusted |
|---|---|---|
| Kubernetes | Projected service account token, mounted in the pod | The kubelet requests it for that specific pod |
| SPIFFE / SPIRE | SVID from a local socket | SPIRE checks attributes of the calling process, such as its pod or user |
| Cloud VM | Identity token from the metadata service | The cloud provider knows which VM is asking |
| GitHub Actions | The job's OIDC token | GitHub started the job |
| Your own orchestrator | One-time or short-lived token given to each agent at launch | The orchestrator started the agent |

**Why not send it straight to the AS?** It is usually meant for use with the Platform: its `aud` and
format are wrong for the AS, and it may name the workload by something other than the Agent
Identifier. The WIP checks it, maps it to an Agent Identifier and signs a WAG for one AS. Outside
servers then only need to trust the WIP, not the cluster or cloud behind it.

**The exchange is optional.** A WIP that is also the orchestrator can mint the WAG and hand it
straight to the agent. Exchange is more useful when agents run for a long time and need fresh WAGs,
or need WAGs for several servers.

Two things to get right:

- **One credential per agent.** If ten agents share a service account, that credential alone can't
  tell the WIP which of them is asking.
- **Short-lived, and accepted only by the WIP.** Anyone who steals it can get WAGs as that agent.

### Why exchange the launch token?

Because the launch token and the WAG usually do different jobs:

| | Launch token | WAG |
|---|---|---|
| Says | "I'm this workload", to the Platform | "This is agent X", to an outside AS |
| Accepted by (`aud`) | The WIP only | One specific AS |
| Signed by | Often the cluster or cloud | The WIP, which the AS has registered |
| Used | Each time the agent needs a WAG | Normally once |

The examples below show two launch tokens, each followed by a WAG the WIP could issue for it. All
are decoded, with made-up values, and the launch tokens are shortened.

**Example 1: an agent in a Kubernetes pod.** The launch token is a projected service account token:

```json
{ "alg": "RS256", "kid": "cluster-key-1" }
.
{
  "iss": "https://kubernetes.default.svc.cluster.local",
  "sub": "system:serviceaccount:agents:db-migration",
  "aud": [
    "https://wip.example.com"
  ],
  "exp": 1785275280,
  "iat": 1785271680,
  "nbf": 1785271680,
  "jti": "5b0c7e1e-2f5d-4a35-9d0b-0a6f3c1f8e21",
  "kubernetes.io": {
    "namespace": "agents",
    "pod": {
      "name": "db-migration-7f3d9",
      "uid": "c1a6f0d2-8f0b-4b7e-a3c5-6d2e9b40f713"
    },
    "serviceaccount": {
      "name": "db-migration",
      "uid": "0e9d4b7a-51c3-4d0f-8a26-f7b1c3e5d908"
    }
  }
}
```

The WIP looks up which agent runs in that pod and signs a WAG for one AS:

```json
{ "typ": "oauth-wag+jwt", "alg": "ES256", "kid": "wip-key-1" }
.
{
  "iss": "https://wip.example.com",
  "sub": "agent/7f3d9as3",
  "aud": "https://as.saas.example",
  "exp": 1785272000,
  "iat": 1785271700,
  "jti": "7d0f5a2b-93c8-4f0e-9c33-1b6a0e6d5f10",
  "scope": "tickets:read comments:write"
}
```

**Example 2: an agent in a GitHub Actions job.** The launch token is the job's OIDC token:

```json
{ "typ": "JWT", "alg": "RS256", "kid": "github-key-1" }
.
{
  "iss": "https://token.actions.githubusercontent.com",
  "sub": "repo:example-org/release-agent:ref:refs/heads/main",
  "aud": "https://wip.example.com",
  "exp": 1785271980,
  "iat": 1785271680,
  "nbf": 1785271680,
  "jti": "a2f4c6d8-1b3e-4f5a-9c7d-2e4f6a8b0c1d",
  "repository": "example-org/release-agent",
  "ref": "refs/heads/main",
  "run_id": "1234567890"
}
```

The WIP maps that repository and branch to an agent and signs a WAG for a different AS:

```json
{ "typ": "oauth-wag+jwt", "alg": "ES256", "kid": "wip-key-1" }
.
{
  "iss": "https://wip.example.com",
  "sub": "agent/q81xk2pd",
  "aud": "https://as.registry.example",
  "exp": 1785272000,
  "iat": 1785271700,
  "jti": "e8b1d3f5-6a7c-4e9d-8b2f-4c6d8e0f1a3b",
  "scope": "packages:publish"
}
```

Neither launch token names an agent by its Agent Identifier; the WIP adds that. An AS that follows
the draft would also reject both of them: the `typ` is missing or wrong, the `aud` is the WIP, and
the issuer isn't one it has registered as a WIP. After the exchange, outside servers only need to
trust the WIP, not the cluster or cloud behind it.

### When the exchange can be skipped

If the orchestrator is also the WIP, the token it provides at launch can simply *be* the WAG:

1. The orchestrator starts the agent and gives it a WAG for the AS.
2. The agent sends the WAG to the AS as `assertion` and gets an access token.

That suits a short task with one known AS. Otherwise a single WAG from launch often isn't enough:

- **It runs out.** A WAG lasts minutes and there is no refresh token, so the agent needs a new WAG
  for each new access token. An AS may also refuse a reused `jti`, as this repository does.
- **The AS may not be known yet.** Each WAG is for one AS, and an agent may only find out which APIs
  it needs while it is working.
- **The exchange is a checkpoint.** Each time, the WIP can check that the agent is still running and
  still allowed, and refuse or narrow its access.

A long-running agent needs its launch token renewed too. Kubernetes does this by updating the
mounted file. A custom orchestrator has to provide its own way.

## Could the AS take the WAG through token exchange instead?

Token exchange can technically carry a WAG. The draft registers
`urn:ietf:params:oauth:token-type:wag`, so a client could send it as `subject_token` with that
`subject_token_type`. **The draft doesn't define that.** It defines the WAG only as a
`jwt-bearer` assertion, and its processing rules (`aud`, `typ`, per-issuer keys, no refresh token,
access token lifetime) are written for that grant.

An AS that accepts WAGs through token exchange would be using its own extension. Interoperable
clients should use `jwt-bearer`.

OpenAI's Codex has client code for a related extension: it sends a WAG as `subject_token` to a
company's broker and gets back another WAG, signed by the broker, for a partner's AS. The partner's
AS can still use `jwt-bearer` as the draft defines it. See [WAG in Codex](wag-in-codex.md).

## Acting for a user: token exchange with delegation

When an agent acts on behalf of a user, the flow to use is token exchange, specifically
*delegation* (RFC 8693 section 1.1). A WAG on its own can't do this: it says "this is agent X", with
nothing about a user.

Both identities go into the exchange (values are shown unencoded):

```text
POST /token
grant_type         = urn:ietf:params:oauth:grant-type:token-exchange
subject_token      = <the user's access token>      who it's for
subject_token_type = urn:ietf:params:oauth:token-type:access_token
actor_token        = <the agent's own credential>   who is acting
actor_token_type   = urn:ietf:params:oauth:token-type:jwt
resource           = https://api.example.com
scope              = calendar.read
```

The access token that comes back should name both. If it is a JWT, its claims include:

```json
{
  "iss": "https://as.example.com",
  "sub": "user-123",
  "act": {
    "iss": "https://wip.example.com",
    "sub": "agent/7f3d9as3"
  },
  "aud": "https://api.example.com",
  "scope": "calendar.read"
}
```

`sub` is still the user, and `act` is the agent acting for them. `act` carries its own `iss` because
an Agent Identifier is only unique within its WIP.

The two input tokens come from different places: the `subject_token` from the user logging in, and
the `actor_token` from the Platform, which vouches for the agent
([how the agent gets its first token](#how-the-agent-gets-its-first-token)).

RFC 8693 makes `actor_token` optional and leaves it to the AS to decide whether this agent may act
for this user.

## Using a WAG as the actor token

**This section is not specified by either document.** It shows the direction the draft points to
("compose with delegation mechanisms in which the workload is the actor"), written in RFC 8693's
terms.

```text
┌─ The draft: the agent acts for itself ─────────────────────────────────────────────┐
│                                                                                    │
│ jwt-bearer  assertion = WAG (sub = agent/7f3d9as3)                                 │
│      ──► access token whose subject is the agent                                   │
│                                                                                    │
└────────────────────────────────────────────────────────────────────────────────────┘
┌─ Possible: the WAG is the actor token (not defined by either spec) ────────────────┐
│                                                                                    │
│ token-exchange  subject_token = the user's token                                   │
│                 actor_token   = WAG (the agent)                                    │
│      ──► token for the user, with act: { iss: <WIP issuer>, sub: agent/7f3d9as3 }  │
│                                                                                    │
└────────────────────────────────────────────────────────────────────────────────────┘
```

In that composition:

- The `act` claim of RFC 8693 section 4.1 would identify the agent as the current actor, by the
  WAG's `iss` and `sub`.
- `may_act` (section 4.4) in the user's token could say which agents may act for that user.
- The WAG trust rules (registered issuer, `typ`, keys from the registration only) would still apply
  when the AS checks the `actor_token`.

How exactly WAG and delegation fit together is still open. The draft lists agent ownership as an
open issue.

## In this repository

- `wag.Wag.TokenTypeUri` holds `urn:ietf:params:oauth:token-type:wag`.
- `wag.provider.WorkloadIdentityProvider.issueWag` is what a WIP's token exchange endpoint would call
  once it has checked the `subject_token`. That endpoint isn't implemented here, because the draft
  leaves WAG issuance to the Platform.
- `wag.server.token.TokenEndpoint` implements hop 2, the `jwt-bearer` grant, and returns
  `unsupported_grant_type` for `urn:ietf:params:oauth:grant-type:token-exchange`.

[wag]: https://datatracker.ietf.org/doc/html/draft-carleton-workload-authz-grant-02
[rfc8693]: https://www.rfc-editor.org/rfc/rfc8693
[idjag]: https://datatracker.ietf.org/doc/draft-ietf-oauth-identity-assertion-authz-grant/
