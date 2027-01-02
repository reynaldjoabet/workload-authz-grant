# WAG in Authlete

What Authlete's Java libraries say and do about Workload Authorization Grant (WAG), and their Scala
port in [modules/authlete](../modules/authlete/src/main/scala/wag/authlete). The original wording of every comment is in
[wag-in-authlete-comments.md](wag-in-authlete-comments.md). The tests check the types, the JSON names and the token
endpoint without an Authlete server.

The Authlete server must be version 3.0.41 or later.

## What it does

A workload (an AI agent, in WAG terms) sends the token endpoint a signed JWT from its Workload Identity
Provider, with the grant type `urn:ietf:params:oauth:grant-type:jwt-bearer`. Authlete checks the JWT and
issues an access token. That token belongs to the workload and **not to any OAuth client**, so the
response has workload information instead of client information.

### The flow

Getting an access token. "Authlete" is the Authlete server, and the token endpoint is yours, for example
`AuthleteTokenRoutes`:

```text
┌──────────┐              ┌────────────────┐                ┌──────────┐      ┌───────────────────┐
│ Workload │              │ Token endpoint │                │ Authlete │      │ Identity Provider │
└─────┬────┘              └────────┬───────┘                └─────┬────┘      └─────────┬─────────┘
      │                            │                              │                     │
      │ 1  a signed WAG            │                              │                     │
      │◄───────────────────────────┼──────────────────────────────┼─────────────────────┤
      │                            │                              │                     │
      │ 2  POST /token             │                              │                     │
      │    grant_type=…:jwt-bearer │                              │                     │
      │    assertion=<the WAG>     │                              │                     │
      │    resource=<the API>      │                              │                     │
      ├───────────────────────────►│                              │                     │
      │                            │                              │                     │
      │                            │ 3  POST /auth/token          │                     │
      │                            │    parameters=<the form>     │                     │
      │                            ├─────────────────────────────►│                     │
      │                            │                              │                     │
      │                            │                              │ 4  reads metadata   │
      │                            │                              │    and public keys  │
      │                            │                              ├────────────────────►│
      │                            │                              │                     │
      │                            │                              │ 5  checks the WAG,  │
      │                            │                              │    issues the token │
      │                            │                              │                     │
      │                            │ 6  action=JWT_BEARER         │                     │
      │                            │    wagUsed=true              │                     │
      │                            │    responseContent, workload │                     │
      │                            │◄─────────────────────────────┤                     │
      │                            │                              │                     │
      │ 7  200 responseContent     │                              │                     │
      │◄───────────────────────────┤                              │                     │
      │                            │                              │                     │
```

- Step 1 happens in the workload's own platform; the draft doesn't say how. Everything else needs no
  registration of the workload.
- The token endpoint doesn't look inside the WAG. It passes the form on (3) and returns Authlete's answer
  unchanged (7).
- If Authlete refuses the request, step 6 is `BAD_REQUEST` with an error, and step 7 is a 400 with that error.
- If `wagUsed` is `false` in step 6, it was an ordinary JWT grant and **nobody has checked its signature yet**: see
  [the token request](#the-token-request-tokenresponse).
- Step 4 is drawn once; the comments don't say whether Authlete keeps the keys for later requests.

Using the access token, when the resource server asks Authlete about it:

```text
┌──────────┐                      ┌─────────────────┐                             ┌──────────┐
│ Workload │                      │ Resource server │                             │ Authlete │
└─────┬────┘                      └────────┬────────┘                             └─────┬────┘
      │                                    │                                            │
      │ 1  API request, Bearer <the token> │                                            │
      ├───────────────────────────────────►│                                            │
      │                                    │                                            │
      │                                    │ 2  POST /auth/introspection                │
      │                                    ├───────────────────────────────────────────►│
      │                                    │                                            │
      │                                    │ 3  workload, roles, groups, entitlements   │
      │                                    │◄───────────────────────────────────────────┤
      │                                    │                                            │
      │                                    │ 4  decides from these, not from            │
      │                                    │    the nickname                            │
      │                                    │                                            │
      │ 5  API response                    │                                            │
      │◄───────────────────────────────────┤                                            │
      │                                    │                                            │
```

A resource server that receives JWT access tokens can skip steps 2 and 3: the token has the same four claims.

## Settings: `Service`

| Property | Type | Meaning |
|---|---|---|
| `wagSupported` | boolean | Whether the service supports WAG |
| `workloadIdentityProviders` | `WorkloadIdentityProvider[]` | The trusted providers, whose WAG JWTs are accepted |
| `wagResourceOptional` | boolean | Whether a WAG request may leave out the `resource` parameter |

Both flags are `false` in a new `Service` object.

### `WorkloadIdentityProvider`

| Property | Required | Meaning |
|---|---|---|
| `identifier` | yes | The provider's issuer identifier: an HTTP-accessible URL with no query or fragment |
| `tenantClaimName` | no | The claim that tells providers apart when they share one issuer identifier, e.g. `tenant` |

- If `tenantClaimName` is set, every WAG from that provider must contain the claim.
- A JWK Set can't be entered directly. The provider must publish its keys and name their location as
  `jwks_uri` in its metadata.

```scala
val provider = WorkloadIdentityProvider()
  .setIdentifier("https://acme.agents.platform.example")
  .setTenantClaimName("tenant")

val service = Service()
  .setWagSupported(true)
  .setWorkloadIdentityProviders(Array(provider))
```

## The token request: `TokenResponse`

`action` is `JWT_BEARER`, as for any JWT authorization grant. `wagUsed` says whether it was a WAG:

| | Ordinary JWT grant (`wagUsed` = `false`) | WAG (`wagUsed` = `true`) |
|---|---|---|
| Signature of the assertion | **Not checked**: you must check it | Checked by Authlete |
| Access token | You create it, e.g. with `/api/auth/token/create` | Issued by Authlete |
| `getResponseContent()` | `null`: you build the response | The response body, ready to send |
| Who the token is for | | The workload in `getWorkload()` |

So look at `wagUsed` before treating `JWT_BEARER` as an ordinary grant. For a WAG, answer:

```http
HTTP/1.1 200 OK
Content-Type: application/json
Cache-Control: no-store
Pragma: no-cache

(the value of getResponseContent())
```

The JAX-RS and Jakarta `TokenRequestHandler` classes do this.

### What Authlete checks

Most checks are those of an ordinary JWT grant: `assertion` is given and is a JWT; `iss` and `sub` are
strings; `aud` names the service's issuer identifier or token endpoint; `exp` has not passed; and `nbf`, if
present, has. For a WAG, Authlete also:

1. checks that `aud` has a single value: an array of two or more is an error;
2. checks that `iat` is present and not in the future;
3. checks that `jti` is present and a string;
4. checks that `iss` is the identifier of a registered Workload Identity Provider;
5. checks that the claim named by `tenantClaimName` is present, if one is set;
6. checks that `nickname`, if present, is a string;
7. checks that `scope`, if present, is a string;
8. verifies the signature.

### `Workload`

| Property | Claim in the WAG | Meaning |
|---|---|---|
| `provider` | `iss` | The issuer identifier of the Workload Identity Provider |
| `tenant` | the one named by `tenantClaimName` | The tenant identifier |
| `identifier` | `sub` | The workload identifier, also called the agent identifier |
| `nickname` | `nickname` | A human-readable name |

## Using the access token: `IntrospectionResponse`

| Property | Available when |
|---|---|
| `workload` | The access token was issued with a WAG |
| `roles` | The same, and the WAG had a `roles` claim |
| `groups` | The same, and the WAG had a `groups` claim |
| `entitlements` | The same, and the WAG had an `entitlements` claim |

The last three correspond to the RFC 9068 claims of the same names. If the service issues JWT access
tokens, their payload has the same four claims.

## In Scala: `modules/authlete`

A token endpoint that supports WAG through Authlete. It is compiled as
[ExampleServer.scala](../modules/authlete/src/test/scala/wag/authlete/ExampleServer.scala):

```scala
// Client.default accepts any TLS certificate; this one checks them.
val verifyingClient: Layer[Throwable, Client] =
  (ZLayer.succeed(Client.Config.default.ssl(ClientSSLConfig.FromSystemTrustStore)) ++
    ZLayer.succeed(NettyConfig.defaultWithFastShutdown) ++
    DnsResolver.default) >>> Client.live

Server
  .serve(AuthleteTokenRoutes())
  .provide(
    Server.default, // configure TLS here, or in a proxy in front of it
    TokenRequestHandler.layer,
    TokenRequestHandlerSpi.none, // enough for WAG: Authlete issues the token
    AuthleteClient.http,
    AuthleteConfig.layer, // AUTHLETE_BASE_URL, AUTHLETE_SERVICE_ID, AUTHLETE_ACCESS_TOKEN
    verifyingClient
  )
```

Share one handler per server instance. `TokenRequestHandler.layer` allows 256 concurrent
requests by default. Replace it with `TokenRequestHandler.limited(wag.model.TokenRequestLimit(32))`
to set a different limit. Direct callers now allocate the handler once with
`TokenRequestHandler.make(client, spi)` in ZIO instead of calling the constructor.

Authlete verifies the assertion remotely, so even an invalid grant can occupy a slot.
The limit covers SPI hooks and all Authlete calls for one request. Excess requests get
503 with `temporarily_unavailable` and `Retry-After: 1` without queuing. Size the limit
against the HTTP connection pool and the upstream budget across replicas. Rate-limit
at the proxy too, since the handler limit starts after the route reads the form.

The route rejects repeated or comma-joined Authorization, DPoP and client attestation
headers with 400. Configure proxies to reject duplicates before any header rewriting
that would discard one of the values.

Turn WAG on for the service, once:

```scala
val settings = WagServiceConfig(
  supported = true,
  List(WorkloadIdentityProvider(IssuerId("https://acme.agents.platform.example"), Some(ClaimName("tenant"))))
)

client.getService().flatMap(service => client.updateService(settings.applyTo(service)))
```

A resource server reads the workload from an introspection response with `WorkloadAccess.from(response)`.

### Java class to Scala class

| Java | Scala |
|---|---|
| `TokenRequestHandler` | `token.TokenRequestHandler` |
| `TokenRequestHandler.Params` | `token.TokenRequestParams` |
| `TokenRequestHandlerSpi`, `TokenRequestHandlerSpiAdapter` | `token.TokenRequestHandlerSpi`, whose methods all have a default |
| `BaseTokenEndpoint` | `http.AuthleteTokenRoutes` (`POST /token`) |
| `AuthleteApiImplV3` | `AuthleteClient`, with the eight APIs a WAG server needs |
| `Options` | `RequestOptions` |
| `Workload`, `WorkloadIdentityProvider` | The same names in `model`, with refined types |
| `Service`: the WAG properties | `model.WagServiceConfig` |
| `TokenResponse`: the WAG properties | `model.WagTokenResponse` |
| `IntrospectionResponse`: the WAG properties | `model.WorkloadAccess` |

The requests and responses themselves are still the classes of `authlete-java-common`.

### What differs from Java

- **Authlete 3.x only.** `AuthleteApiImpl`, for 2.x, isn't ported: WAG and `/backchannel/logout/token` don't exist
  there.
- **Client certificates** come only from the server's own TLS connection. Java also reads them from request headers,
  which any caller can set unless a proxy removes them. Behind a proxy that ends TLS, call `TokenRequestHandler`
  yourself with the certificate the proxy verified.
- **A failure** answers 500 with a fixed text, and the cause is only logged. Java puts the exception's message in the
  body.
- **DPoP on the calls to Authlete** (`wrapWithDpop`) isn't ported, nor are the HTTP headers of Authlete's answers.

## Compared with the draft

These are our notes, not Authlete's. The draft is [draft-carleton-workload-authz-grant-02][draft], an Internet-Draft
and not an RFC. We compared it with Authlete's comments and Java code, not with a running Authlete server.

### Where Authlete goes further

| Subject | Draft | Authlete |
|---|---|---|
| Telling the resource server who is calling | Says nothing about it | Introspection returns a `workload`: provider, tenant, identifier and nickname. JWT access tokens carry it as a claim |
| Roles, groups and entitlements | Claims may be used for permissions, but their names are left open (section 6.2) | Uses the names `roles`, `groups` and `entitlements` from RFC 9068, and passes them from the WAG to introspection and JWT access tokens |
| The tenant | Used to find the registration (sections 6.1 and 6.3) | Also handed on, as `workload.tenant`, so a resource server can keep tenants apart |
| `resource` left out | Recommended to send it; the server may refuse a request without it (section 5) | A setting per service, `wagResourceOptional`. It is off by default, so `resource` is required |
| `nickname` and `scope` | Describes them, with no check of their JSON type (section 5.1) | A value that isn't a string is refused |
| Where keys come from | Entered directly, from a URL or from metadata; a URL is recommended so that keys can change (section 6.1) | Metadata only, so keys can always change without an administrator |
| WAG or ordinary JWT grant | Both use the same grant type | `wagUsed` tells the application which one it was, and so whether the signature was checked |

The first three are the real additions: the draft ends when the token is issued, and Authlete also defines what the
resource server learns from it. The others are choices that the draft leaves open.

Requiring `iat`, `jti` and a single `aud` value isn't an addition: the draft requires them too (section 5.1).

### Where it does less, or doesn't say

"Not mentioned" means that the comments don't say; the Authlete server may still do it.

| Draft | Authlete's comments |
|---|---|
| A shared issuer's registration names a claim **and the value** it must have (sections 6.1 and 6.3) | Only the claim's name is registered, and the check is that the claim is present. The value is in `workload.tenant`, so check there that the tenant is one you expect |
| An assertion whose `typ` isn't `oauth-wag+jwt` must be refused (section 6.1) | Not mentioned |
| `nickname` must not be used for authorization or as an identifier, by anyone it is passed to (section 10) | Passed to the resource server and called human-readable, with no warning |
| No refresh tokens for this grant (section 5) | Not mentioned |
| Whether a reused `jti` must be refused is an open issue (section 9) | `jti` must be present; reuse is not mentioned |
| The server can cap new agents per provider (section 10) | Not mentioned |
| Keys can be entered directly (section 6.1) | Not supported: a provider that publishes no metadata can't be used |

[draft]: https://www.ietf.org/archive/id/draft-carleton-workload-authz-grant-02.txt
