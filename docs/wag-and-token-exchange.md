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

## Could the AS take the WAG through token exchange instead?

Token exchange can technically carry a WAG. The draft registers
`urn:ietf:params:oauth:token-type:wag`, so a client could send it as `subject_token` with that
`subject_token_type`. **The draft doesn't define that.** It defines the WAG only as a
`jwt-bearer` assertion, and its processing rules (`aud`, `typ`, per-issuer keys, no refresh token,
access token lifetime) are written for that grant.

An AS that accepts WAGs through token exchange would be using its own extension. Interoperable
clients should use `jwt-bearer`.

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
- `wag.provider.WorkloadIdentityProvider.mint` is what a WIP's token exchange endpoint would call
  once it has checked the `subject_token`. That endpoint isn't implemented here, because the draft
  leaves WAG issuance to the Platform.
- `wag.server.token.TokenEndpoint` implements hop 2, the `jwt-bearer` grant, and returns
  `unsupported_grant_type` for `urn:ietf:params:oauth:grant-type:token-exchange`.

[wag]: https://datatracker.ietf.org/doc/html/draft-carleton-workload-authz-grant-02
[rfc8693]: https://www.rfc-editor.org/rfc/rfc8693
[idjag]: https://datatracker.ietf.org/doc/draft-ietf-oauth-identity-assertion-authz-grant/
