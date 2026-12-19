# Workload Authorization Grant (WAG), explained

Based on [draft-carleton-workload-authz-grant-02](https://datatracker.ietf.org/doc/html/draft-carleton-workload-authz-grant-02)
(2 November 2026). It is an individual Internet-Draft, not a working-group document, so details may
still change. The draft's own open issues are listed in [section 7](#7-what-is-still-open).

## The idea in one sentence

An OAuth authorization server (AS) trusts a **platform's identity issuer** once. After that, any
agent the platform creates can get an access token by showing a short-lived JWT, signed by that
issuer, that names the agent. Nobody has to register the agent at the AS.

**Analogy:** the Workload Identity Provider is a passport office, and the AS is a border check
that has decided once to accept that country's passports. Each passport (the WAG) names one holder
(`sub`), says which border it is for (`aud`) and expires within minutes. The border doesn't need a
file on each traveller in advance. It checks the stamp and applies its own rules.

## 1. The problem it removes

```text
┌─ Without WAG: register every agent at every AS ──────────────────┐
│                                                                  │
│ Agent A ──► AS 1   client_id + secret, created by an admin       │
│ Agent A ──► AS 2   another client_id + secret                    │
│ Agent B ──► AS 1   another one ...                               │
│                                                                  │
│ N agents x M servers = N x M registrations to keep alive.        │
│ In practice agents end up sharing one credential, so the AS      │
│ can no longer tell which agent did what.                         │
│                                                                  │
└──────────────────────────────────────────────────────────────────┘
┌─ With WAG: trust the Platform's issuer once per AS ──────────────┐
│                                                                  │
│ Agent A ─┐  gets a signed JWT        AS 1: "I trust WIP X"       │
│ Agent B ─┼─► from the Platform's     AS 2: "I trust WIP X"       │
│ Agent C ─┘  Workload Identity        (one entry per AS,          │
│             Provider (WIP X)          no per-agent entries)      │
│                                                                  │
│ M registrations in total. A brand-new agent needs no AS setup:   │
│ its first valid JWT is enough.                                   │
│                                                                  │
└──────────────────────────────────────────────────────────────────┘
```

The draft calls per-agent registration "impractical" and says it "creates a heavy maintenance
burden". WAG replaces it with a **Workload Identity Provider registration** at each AS. That
registration is explicitly *not* an RFC 7591 client registration. It creates no `client_id` and no
secret.

## 2. Who is involved

| Role | What it is |
|---|---|
| **Platform** | Creates and runs workloads and manages their lifecycle. The draft calls the workloads **Agents** (AI agents are the main use case). |
| **Workload Identity Provider (WIP)** | The part of the Platform that issues WAGs. It has an issuer id (an https URL) and signing keys. |
| **Agent** | One workload. It is identified by an **Agent Identifier**, which goes in the JWT's `sub`. |
| **Authorization Server (AS)** | An ordinary OAuth AS, typically run by a third party such as a SaaS vendor. It keeps WIP registrations and issues access tokens. |
| **Resource Server (RS)** | The API the agent wants to call. It accepts the AS's access tokens as usual. |

## 3. The flow

```text
┌──────────────────┐      ┌──────────────────┐      ┌──────────────────┐      ┌──────────────────┐
│Workload Identity │      │      Agent       │      │  Authorization   │      │     Resource     │
│  Provider (WIP)  │      │  (the workload)  │      │   Server (AS)    │      │   Server (RS)    │
└─────────┬────────┘      └─────────┬────────┘      └─────────┬────────┘      └─────────┬────────┘
          │                         │                         │                         │
══ 1. Once per (WIP, AS) pair: an AS admin registers the WIP ═════════════════════════════════════
          │                         │                         │                         │
          │                         │                         │ admin enters:           │
          │                         │                         │ - WIP issuer id         │
          │                         │                         │ - where its keys are    │
          │                         │                         │ - tenant claim (opt.)   │
          │                         │                         │                         │
          │                         │ fetch JWK Set (HTTPS)   │                         │
          │                         │ jwks_uri or JWKS URL    │                         │
          │◄────────────────────────┼─────────────────────────│                         │
          │                         │ public keys             │                         │
          │─────────────────────────┼────────────────────────►│                         │
          │                         │                         │                         │
══ 2. Per agent: the Platform creates it (nothing is sent to AS or RS) ═══════════════════════════
          │                         │                         │                         │
          │ Platform creates the    │                         │                         │
          │ Agent and assigns       │                         │                         │
          │ sub = agent/7f3d9as3    │                         │                         │
          │────────────────────────►│                         │                         │
          │                         │                         │                         │
══ 3. Per access: get a WAG, trade it for an access token, call the API ══════════════════════════
          │                         │                         │                         │
          │ ask for a WAG for AS    │                         │                         │
          │ (how: out of scope,     │                         │                         │
          │ e.g. token exchange)    │                         │                         │
          │◄────────────────────────│                         │                         │
          │ WAG = signed JWT        │                         │                         │
          │ typ: oauth-wag+jwt      │                         │                         │
          │ sub: agent/7f3d9as3     │                         │                         │
          │ aud: AS issuer id       │                         │                         │
          │────────────────────────►│                         │                         │
          │                         │                         │                         │
          │                         │ POST /token             │                         │
          │                         │ grant_type=urn:...      │                         │
          │                         │   :jwt-bearer           │                         │
          │                         │ assertion=<WAG>         │                         │
          │                         │ resource=<RS URI>       │                         │
          │                         │────────────────────────►│                         │
          │                         │                         │ validates the WAG,      │
          │                         │                         │ applies its policy      │
          │                         │                         │ (section 5 below)       │
          │                         │ access_token            │                         │
          │                         │ (no refresh token)      │                         │
          │                         │◄────────────────────────│                         │
          │                         │                         │                         │
          │                         │                         │ API request with        │
          │                         │                         │ the access token        │
          │                         │─────────────────────────┼────────────────────────►│
          │                         │                         │ response                │
          │                         │◄────────────────────────┼─────────────────────────│
          │                         │                         │                         │
```

What each phase does:

1. **Once per (WIP, AS) pair.** An AS administrator records the WIP's issuer id and where its
   keys are. The keys can be a JWK Set entered by hand, a JWK Set URL, or the `jwks_uri` from the
   issuer's RFC 8414 / OIDC discovery metadata. If metadata is used, its `issuer` must equal the
   registered issuer id exactly. The draft recommends publishing keys at a URL so they can rotate
   with no admin action. The admin can also set policy here, for example which claim values map to
   which permissions. *"Nothing about individual Agents is exchanged."* How this registration
   happens (UI, API, who may do it) is out of scope.
2. **Per agent.** The Platform creates the agent and gives it an Agent Identifier, for example
   `agent/7f3d9as3`. The identifier is opaque, unique within that WIP, never reused and immutable.
   *Nothing is sent to the AS or the RS.* This is the step that makes WAG worthwhile: creating
   agents costs the AS nothing.
3. **Per access.** The agent gets a WAG from the WIP. The draft leaves the mechanism out of scope.
   Its only example is RFC 8693 token exchange with `requested_token_type` and `issued_token_type`
   set to `urn:ietf:params:oauth:token-type:wag`. The agent then makes a standard RFC 7523 JWT bearer
   token request. The AS validates it and returns an access token, and the agent calls the RS.
   For the credential the agent shows the WIP, see
   [how the agent gets its first token](wag-and-token-exchange.md#how-the-agent-gets-its-first-token).

### The token request on the wire

The draft has no full HTTP example. The request below follows the parameters it requires
(RFC 7523 section 2.1, plus `resource` from RFC 8707), and the response is a standard RFC 6749
response. Both are **illustrative**.

```http
POST /token HTTP/1.1
Host: as.saas.example
Content-Type: application/x-www-form-urlencoded

grant_type=urn%3Aietf%3Aparams%3Aoauth%3Agrant-type%3Ajwt-bearer
&assertion=eyJ0eXAiOiJvYXV0aC13YWcrand0IiwiYWxnIjoiRVMyNTYi...
&resource=https%3A%2F%2Fapi.saas.example%2F
```

```http
HTTP/1.1 200 OK
Content-Type: application/json
Cache-Control: no-store

{
  "access_token": "2YotnFZFEjr1zCsicMWpAA",
  "token_type": "Bearer",
  "expires_in": 300,
  "scope": "tickets:read comments:write"
}
```

Things to notice:

- **No client authentication and no `client_id`.** The agent may call the token endpoint without
  authenticating as a client (RFC 7523 section 3.1). The draft attaches no meaning to `client_id`,
  and the AS **MUST NOT** require a client registration per agent.
- **No `scope` parameter.** The scopes the agent wants are carried in the assertion's `scope`
  claim, and the AS may grant a subset.
- **`resource` is RECOMMENDED.** An AS may refuse a request without it, using `invalid_target`.
- **No refresh token, ever.** The access token SHOULD NOT significantly outlive the assertion. When
  it expires, the agent gets a fresh WAG.

## 4. The WAG itself

It is a signed JWT (JWS compact form).

```text
┌─────────────────────────────────────────────────────────────────────┐
│ JOSE header                                                         │
├───────────┬──────┬──────────────────────────────────────────────────┤
│ typ       │ MUST │ "oauth-wag+jwt" (used for nothing else)          │
│ alg       │ -    │ signing algorithm, e.g. ES256                    │
│ kid       │ -    │ which WIP key signed it                          │
├───────────┴──────┴──────────────────────────────────────────────────┤
│ Claims                                                              │
├───────────┬──────┬──────────────────────────────────────────────────┤
│ iss       │ MUST │ WIP issuer id: https URL, no query or fragment   │
│ sub       │ MUST │ Agent Identifier: opaque, unique within the      │
│           │      │ WIP, never reassigned, compared case-sensitively │
│ aud       │ MUST │ the AS issuer id (a single value)                │
│ exp/iat   │ MUST │ short validity window (example: 300 s)           │
│ jti       │ MUST │ unique id; lets the AS detect replay             │
│ scope     │ opt. │ scopes the WIP asks for; AS may grant fewer      │
│ nickname  │ opt. │ display name only, never used for authz          │
│ tenant    │ opt. │ tells WIPs apart that share one issuer           │
│ (others)  │ opt. │ e.g. roles; the AS policy may use them           │
└───────────┴──────┴──────────────────────────────────────────────────┘
```

The draft's example, decoded:

```json
{ "typ": "oauth-wag+jwt", "alg": "ES256", "kid": "key-2026-10" }
.
{
  "iss": "https://acme.agents.platform.example",
  "sub": "agent/7f3d9as3",
  "nickname": "Database Migration helper",
  "roles": ["databases-team"],
  "aud": "https://as.saas.example",
  "exp": 1785271980,
  "iat": 1785271680,
  "jti": "7d0f5a2b-93c8-4f0e-9c33-1b6a0e6d5f10",
  "scope": "tickets:read comments:write"
}
```

Why the claims are shaped this way:

- **`typ: oauth-wag+jwt`** stops one kind of JWT being used as another (RFC 8725 section 3.11). An
  ID token or ID-JAG from the same issuer can't pass as a WAG, and a WAG can't pass as one of them.
- **`aud` = one AS** means a WAG minted for AS 1 is useless at AS 2.
- **A short `exp` plus `jti`** limits what a stolen WAG is worth. It is a bearer token, so whoever
  holds it can use it until it expires.
- **`nickname` is for humans only**, for example in an audit log or a consent screen. It is free
  text and not unique, so it must never be used for authorization or as an identifier.
- **Extra claims such as `roles`** are how the Platform passes on facts the AS can write policy
  against. The meaning is local: `databases-team` from WIP X does not have to mean the same thing as
  `databases-team` from WIP Y.

### Why it is called a grant

In OAuth, and in this draft, "grant" means **what the client presents**, so the WAG itself is the
grant: Workload Authorization *Grant*. It is not the access the agent ends up with.

| Term | What it is |
|---|---|
| Grant (or authorization grant) | What the agent presents to the AS: here, the WAG |
| Assertion | The same JWT, named after the `assertion` parameter that carries it |
| Grant type | How it is presented: `grant_type=urn:ietf:params:oauth:grant-type:jwt-bearer` |
| Access token | What the AS returns if it accepts the grant |

The verb is the confusing part: the agent presents a *grant*, and the AS then *grants* some scopes.
To keep them apart, this repository calls the result `GrantedAccess`: the scopes and resource that
the AS's `AuthorizationPolicy` allowed.

## 5. What the AS checks

The draft gives these as MUST rules in one paragraph, not as numbered steps. The order below
follows that paragraph, with the RFC 7519/7523 checks added.

```text
   POST /token  grant_type=...:jwt-bearer  assertion=<WAG>
                              │
                              ▼
┌──────────────────────────────────────────────────────────┐
│ 1. Find the WIP registration                             │──► ✗ invalid_grant
│    iss == registered issuer id (exact string match)      │
│    + the registered tenant claim/value, if one is set    │
│    an assertion may match at most one registration       │
└─────────────────────────────┬────────────────────────────┘
                              ▼
┌──────────────────────────────────────────────────────────┐
│ 2. Check the header                                      │──► ✗ invalid_grant
│    typ == "oauth-wag+jwt"                                │
└─────────────────────────────┬────────────────────────────┘
                              ▼
┌──────────────────────────────────────────────────────────┐
│ 3. Verify the signature                                  │──► ✗ invalid_grant
│    only with keys configured or fetched for THAT         │
│    registration; never jku/jwk/x5u from the token        │
└─────────────────────────────┬────────────────────────────┘
                              ▼
┌──────────────────────────────────────────────────────────┐
│ 4. Check the JWT claims                                  │──► ✗ invalid_grant
│    aud == this AS issuer id (or its token endpoint)      │
│    exp / iat valid; jti replay check (optional)          │
└─────────────────────────────┬────────────────────────────┘
                              ▼
┌──────────────────────────────────────────────────────────┐
│ 5. Identify the agent                                    │
│    key = (registration, sub), never sub alone            │
│    unseen sub? accept it: no per-agent setup             │
└─────────────────────────────┬────────────────────────────┘
                              ▼
┌──────────────────────────────────────────────────────────┐
│ 6. Apply local policy                                    │──► ✗ invalid_scope / invalid_target
│    map claims (e.g. roles) to permissions                │
│    grant scope within the scope claim; check resource    │
└─────────────────────────────┬────────────────────────────┘
                              ▼
                    200 OK: access_token
       (lifetime close to the WAG's, no refresh_token)
```

Details that matter:

- **Keys come only from the registration.** The AS must never verify with a key, or fetch from a
  key location, named inside the assertion (RFC 8725 sections 3.8 and 3.10). Otherwise anyone could
  sign their own WAG and point at their own keys.
- **Identity is the pair (WIP registration, `sub`).** Two platforms could both issue
  `sub: agent/1`. The AS must keep them apart, and the same goes for `jti`.
- **Accepted on first assertion.** An unseen `sub` is not an error. Section 10 of the draft says
  this means the platform can grow the AS's state without limit, so an AS may cap new agents per
  registration.
- **Errors tell you who must act.** `error_description` SHOULD say whether an AS admin must act
  (the WIP isn't trusted, or the agent has no permission) or the Platform must act (the assertion is
  invalid). `error_uri` can link to a fix. Note that this also tells an unauthenticated caller
  which WIPs the AS trusts.

### Multi-tenant issuers

A large platform might sign WAGs for many customers under **one** issuer id. Without anything more,
an AS that registers that issuer trusts *every* customer's agents. Two ways around this:

- **Recommended:** a dedicated issuer id per tenant, for example `https://acme.agents.platform.example`.
- **Otherwise:** the registration names a claim and value, preferably `tenant` (borrowed from
  ID-JAG). An assertion that lacks the claim, or has a different value, doesn't match.

### When the orchestrator is the WIP

*This section is practical advice that goes beyond the draft.*

Often the system that runs the agents also signs their WAGs. That is a natural fit: the orchestrator
starts each agent, so it knows which one is which. The AS can't see where a WAG was signed. What
matters is whether an agent can reach the signing key, or get the WIP to sign whatever it asks for.

```text
┌─ Key out of the agents' reach: sub can be relied on ───────────────┐
│                                                                    │
│ Agent A ──► minting service     checks which agent is asking,      │
│             (holds the key)     then signs a WAG for agent A only  │
│                                                                    │
│ A compromised agent can act only as itself.                        │
│                                                                    │
└────────────────────────────────────────────────────────────────────┘
┌─ Key within the agents' reach: sub proves nothing ─────────────────┐
│                                                                    │
│ Agent A ──► signing key         same process, user or container    │
│                                                                    │
│ A compromised agent can sign a WAG for any sub and any roles.      │
│                                                                    │
└────────────────────────────────────────────────────────────────────┘
```

In the second case every check in the list above still passes, because the signature is real. Audit
logs can't reliably tell the agents apart either. Policy on claims such as `roles` doesn't help, since
the forger picks the claims. A cap on new agents doesn't stop anyone impersonating an existing one.

What the AS can do is limit the damage: a WAG never gets more than its policy allows for that
registration. Treat that policy as **the most the whole orchestrator can do**, not only one agent.

On the Platform side:

1. **Isolate the signing key.** Mint in a separate process or service, ideally with the key in a KMS
   or HSM. Sandbox agents that run untrusted code or read untrusted input.
2. **Derive the identity, don't accept it.** Work out `sub` and `roles` from how the agent was
   launched or authenticated, never from what it asks for. The orchestrator can give each agent its
   own short-lived credential at launch, accepted only by the WIP. A KMS alone doesn't help if any
   agent can request any `sub`.
3. **Limit each agent** to the `aud` values and roles it needs, and log every WAG issued somewhere
   the agents can't write.
4. **Split the trust.** Use separate issuer ids and keys for separate environments or risk levels,
   so one compromise doesn't expose everything.

If the orchestrator also calls APIs itself, give it its own `sub` with few permissions. It can still
mint for every other agent, so protect it as the most privileged component.

If everything runs in one trust domain and the AS doesn't need to tell agents apart, WAG adds
little. One ordinary OAuth client using `private_key_jwt` is simpler.

In this repository, `wag.provider.WorkloadIdentityProvider.issueWag` signs whatever `agent` and `claims`
it is given, and holds the key in memory. Steps 1 to 3 are up to the code that calls it.

## 6. Discovery and how WAG fits with other specs

An AS advertises support in its RFC 8414 metadata:

```json
{
  "issuer": "https://as.example.com",
  "token_endpoint": "https://as.example.com/token",
  "grant_types_supported": ["urn:ietf:params:oauth:grant-type:jwt-bearer"],
  "authorization_grant_profiles_supported": ["urn:ietf:params:oauth:grant-profile:wag"]
}
```

If `authorization_grant_profiles_supported` (from ID-JAG) lists the WAG profile, `jwt-bearer` must
be listed in `grant_types_supported` too.

| Compared with | Difference |
|---|---|
| `client_credentials` / `private_key_jwt` (RFC 7523 client auth) | The JWT there proves that a **registered client** is calling. A WAG's `sub` is an agent the AS has never been told about, vouched for by a trusted issuer. |
| RFC 7523 JWT bearer grant | WAG *is* this grant, profiled: fixed `typ`, required claims, rules for trusting the issuer, no refresh tokens. |
| ID-JAG (draft-ietf-oauth-identity-assertion-authz-grant) | Same shape, but ID-JAG carries a **user's** identity from an enterprise IdP. WAG reuses its `aud`, `scope` and `tenant` claims and its grant-profile metadata. The subject of a WAG is the agent acting **for itself**. |
| RFC 8693 token exchange | Only an optional way for the agent to *get* a WAG from the WIP. |
| WIMSE / SPIFFE | Not mentioned in the draft. |

**Out of scope:** access on behalf of a user or another principal. WAG covers an agent acting as
itself, and is meant to be combined with delegation specs in which the agent is the *actor*.

IANA registrations: the media type `oauth-wag+jwt`, the token type
`urn:ietf:params:oauth:token-type:wag` and the grant profile `urn:ietf:params:oauth:grant-profile:wag`.

## 7. What is still open

From the draft's Open Issues section:

- **Proof of possession.** WAGs and the resulting access tokens are bearer tokens today. The
  options under discussion are sender-constrained access tokens, authenticating the presenting
  instance, or the Platform authenticating as a client. None has been chosen.
- **Replay.** It is not settled whether the AS must reject a reused `jti` while the assertion is
  still valid. For now it stays optional, as in RFC 7523.
- **Agent ownership.** Tracked in the draft's GitHub repo, issue #13.

## The whole thing in five lines

1. The AS admin trusts the Platform's WIP once: its issuer id and its keys.
2. The Platform creates agents freely, and the AS never hears about them.
3. The agent gets a short-lived JWT with `typ: oauth-wag+jwt` from the WIP, with `sub` = the agent
   and `aud` = the AS.
4. The agent POSTs it to `/token` as a `jwt-bearer` assertion, with no client credentials.
5. The AS verifies it with the registered keys, identifies the agent by (WIP, `sub`), applies its
   own policy and returns a short-lived access token with no refresh token.
