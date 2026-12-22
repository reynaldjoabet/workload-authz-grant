# zio-http explained

How [zio-http][zio-http] works: handlers, routes, errors, middlewares, aspects, the server, and how
they fit together. It describes version 3.12.1, the one this library uses, on ZIO 2.

It is based on the source code of that version. What it says about routing, the order of aspects,
errors and the server is checked in
[ZioHttpGuideSpec.scala](../modules/zio/src/test/scala/wag/ZioHttpGuideSpec.scala), which also
compiles the main examples. The examples assume `import zio.*` and `import zio.http.*`.

**Contents:** [In short](#in-short) · [Handler](#handler-your-code) ·
[Route](#route-a-pattern-and-a-handler) ·
[Routes](#routes-the-application) · [Errors](#errors) · [Middleware and aspects](#middleware-and-aspects) ·
[Order](#the-order-of-aspects) · [Built-in ones](#the-built-in-ones) · [Writing your own](#writing-your-own) ·
[Context](#aspects-that-give-the-handler-a-value) · [Services and scopes](#services-and-scopes) ·
[Server](#the-server) · [Requests and responses](#requests-responses-and-bodies) · [Client](#the-client) ·
[WebSocket and Endpoint](#websocket-and-endpoint) · [Testing](#testing) · [Complete example](#a-complete-example) ·
[Pitfalls](#pitfalls) · [In this project](#in-this-project)

## In short

| Piece | What it is |
|---|---|
| `Handler` | A function from a request to a response, as an effect. Your code. |
| `RoutePattern` | A method and a path: `Method.GET / "users" / int("id")`. |
| `Route` | A pattern and its handler. |
| `Routes` | A list of routes. **This is the application.** |
| `Middleware` | Changes `Routes` into other `Routes`. |
| `HandlerAspect` | The usual kind of middleware: can run code before the handler, after it, or both. |
| `Server` | Listens on a port and answers with the routes. |

```text
┌───────────────────────────────────────────────────────────────────────────┐
│ Server: reads HTTP from the network, asks the routes, writes the answer   │
│ ┌───────────────────────────────────────────────────────────────────────┐ │
│ │ Middleware / HandlerAspect: wrapped around the routes with @@         │ │
│ │ ┌───────────────────────────────────────────────────────────────────┐ │ │
│ │ │ Routes: this is the application                                   │ │ │
│ │ │ ┌───────────────────────────────────────────────────────────────┐ │ │ │
│ │ │ │ Route                                                         │ │ │ │
│ │ │ │ ┌────────────────────────┐    ┌─────────────────────────────┐ │ │ │ │
│ │ │ │ │ RoutePattern           │    │ Handler                     │ │ │ │ │
│ │ │ │ │ GET /users/{id}        │ ─► │ (id, request) => response   │ │ │ │ │
│ │ │ │ └────────────────────────┘    └─────────────────────────────┘ │ │ │ │
│ │ │ └───────────────────────────────────────────────────────────────┘ │ │ │
│ │ │ ┌───────────────────────────────────────────────────────────────┐ │ │ │
│ │ │ │ Route                                                         │ │ │ │
│ │ │ │ POST /users -> ...                                            │ │ │ │
│ │ │ └───────────────────────────────────────────────────────────────┘ │ │ │
│ │ └───────────────────────────────────────────────────────────────────┘ │ │
│ └───────────────────────────────────────────────────────────────────────┘ │
└───────────────────────────────────────────────────────────────────────────┘
```

Older articles use `Http` and `HttpApp`. Neither exists in this version: read `Handler` or `Routes`.

You build an application from the inside out:

```text
┌────────────────────────────────────────────────────────────┐
│ a Response, a function, or a ZIO effect                    │
└────────────────────────────────────────────────────────────┘
                               │  handler(...)
                               ▼
┌────────────────────────────────────────────────────────────┐
│ Handler[Env, Err, In, Response]                            │
└────────────────────────────────────────────────────────────┘
                               │  Method.GET / "users" -> ...
                               ▼
┌────────────────────────────────────────────────────────────┐
│ Route[Env, Err]                                            │
└────────────────────────────────────────────────────────────┘
                               │  Routes(route1, route2, ...)
                               ▼
┌────────────────────────────────────────────────────────────┐
│ Routes[Env, Err]                                           │
└────────────────────────────────────────────────────────────┘
                               │  .handleError(...)  @@ aspect
                               ▼
┌────────────────────────────────────────────────────────────┐
│ Routes[Env, Nothing]      ready to serve                   │
└────────────────────────────────────────────────────────────┘
                               │  Server.serve(routes).provide(Server.default)
                               ▼
┌────────────────────────────────────────────────────────────┐
│ a running server                                           │
└────────────────────────────────────────────────────────────┘
```

The smallest one that runs:

```scala
object Main extends ZIOAppDefault {

  val routes: Routes[Any, Nothing] = Routes(
    Method.GET / "hello" -> handler(Response.text("hello"))
  )

  def run = Server.serve(routes).provide(Server.default) // port 8080
}
```

## Handler: your code

```text
Handler[ -R,          +Err,          -In,           +Out ]
          │            │              │             │
          │            │              │             └─ what it gives back, mostly a Response
          │            │              └─ what it takes: (path parameters..., Request)
          │            └─ how it can fail
          └─ the services it needs
```

`handler(...)` builds one from whatever you have:

```scala
handler(Response.ok)                                              // always the same response
handler(ZIO.succeed(Response.ok))                                 // an effect, run for each request
handler((request: Request) => Response.text(request.path.toString)) // a function
handler((request: Request) => request.body.asString.map(Response.text(_))) // a function that gives an effect
handler((id: Int, _: Request) => Response.text(s"user $id"))      // path parameters first, then the request
```

Write the parameter types: the compiler can't work them out from `handler` alone.

A handler can be changed like a `ZIO`:

| Method | What it changes |
|---|---|
| `map`, `mapZIO`, `flatMap` | The result |
| `contramap` | The input, before the handler sees it |
| `mapError`, `catchAll`, `orElse` | The failure |
| `a >>> b` | Runs `a`, then gives its result to `b` |
| `timeoutFail(response)(duration)` | Fails with that response if it takes too long |
| `sandbox` | Turns every failure and crash into a `Response` |
| `handler @@ aspect` | Puts an aspect on this handler alone |

There are ready-made ones too: `Handler.notFound`, `Handler.fromFile(file)`,
`Handler.fromStream(...)`, `Handler.webSocket(...)`.

## Route: a pattern and a handler

A pattern is a method and path segments, joined with `/`. An arrow joins it to a handler:

```scala
Method.GET / "users" / int("id") / string("part") -> handler { (id: Int, part: String, _: Request) =>
  Response.text(s"$part of $id")
}
```

Each segment that isn't fixed text becomes a parameter of the handler, in the same order. The
request is last.

| Segment | Matches | Gives |
|---|---|---|
| `"users"` | Exactly that text | Nothing |
| `string("name")` | Any one segment | `String` |
| `int("id")`, `long("id")` | A whole number | `Int`, `Long` |
| `boolean("on")` | `true` or `false` | `Boolean` |
| `uuid("id")` | A UUID | `java.util.UUID` |
| `trailing` | The rest of the path, however long | `Path` |

`Method.ANY / ...` matches every standard method.

The name in `int("id")` is only for documentation and error messages. The handler gets its values by
position, so two parameters of the same type can be swapped by mistake without an error.

## Routes: the application

```scala
val users: Routes[Any, Nothing] = Routes(
  Method.GET / "users"                              -> handler(Response.text("all")),
  Method.GET / "users" / int("id")                  -> handler((id: Int, _: Request) => Response.text(s"user $id")),
  Method.GET / "users" / "me"                       -> handler(Response.text("me")),
  Method.GET / "users" / int("id") / string("part") -> handler { (id: Int, part: String, _: Request) =>
    Response.text(s"$part of $id")
  }
)

val all = users.nest("v1") ++ orders // put a prefix in front; join two
```

### How a route is found

The routes are not tried one by one. zio-http builds a tree from them once, with one branch per
method:

```text
GET
└── users                       all users
    ├── me                      the literal is tried first
    └── {id: Int}               then the typed segments
        └── {part: String}
POST
└── users                       another method has a tree of its own
```

| Rule | Example with the routes above |
|---|---|
| Fixed text wins over a parameter, whatever the order they are written in | `/users/me` answers "me", and would even if the id were a `string` |
| `trailing` is used only when nothing else matches | `/files/index` goes to its own route before `/files/...` |
| A segment of the wrong type doesn't match | `/users/abc` is **404**, not 400 |
| A known path with another method doesn't match | `POST /users` is **404** here, not 405 |
| A slash at the end makes no difference | `/users/` finds `/users` |
| `HEAD` isn't answered by `GET` routes | Turn it on with `Server.Config.generateHeadRoutes` |
| The same pattern twice: the last one is used | A warning starting "Duplicate routes detected" is logged |

What `Routes` answers when nothing matches is its `notFound` handler. [The server uses its
own](#the-404-of-a-server).

### One handler per endpoint

Write one handler per endpoint, and group them into one `Routes` object per area. The group handles
the wiring, and each handler does one job. [AuthorizationServerRoutes.scala][routes] has one handler
for `POST /token` and one for the metadata document. Simplified:

```scala
object AuthorizationServerRoutes {
  def apply(metadata: AuthorizationServerMetadata, ...): Routes[TokenEndpoint, Nothing] =
    Routes(
      Method.POST / "token"                                     -> token,
      Method.GET / ".well-known" / "oauth-authorization-server" -> metadataDocument
    )
}
```

| Part | What belongs in it |
|---|---|
| Handler | Reads the request, calls one service method, and turns the result into a response. No business rules. |
| Service (`TokenEndpoint`) | The logic, with no HTTP types, so it can be tested without a server. |
| `Routes` object | The paths, plus what its endpoints share, such as the JSON and error helpers. |
| Middleware | What applies to every route, such as `RequestIdMiddleware`. |

### One application, many groups

The server takes one `Routes` value, and you build it by joining as many smaller ones as you like.
The result is a `Routes` too:

```scala
val app: Routes[TokenEndpoint & RegistrationService, Nothing] =
  AuthorizationServerRoutes(metadata) ++
    WipRegistrationRoutes().nest("admin") @@ adminAuth ++
    HealthRoutes()

Server.serve(app @@ requestLogging)
```

`RegistrationService`, `WipRegistrationRoutes`, `HealthRoutes`, `adminAuth` and `requestLogging` are
made-up names.

- **`++` joins two groups.** The services they need add up in the type, here
  `TokenEndpoint & RegistrationService`. You provide them all once, at `Server.serve`.
- **`.nest("admin")` puts a prefix** in front of every path in that group.
- **`@@` applies a middleware** to what is on its left. It binds tighter than `++`, so `adminAuth`
  covers only the admin routes. `requestLogging` covers everything, because it is applied to the
  finished `app`.

### What the joined routes need, and how they fail

In `Routes[-Env, +Err]`, `Env` is the `R` of a `ZIO`: the services the handlers need. Joining groups
gives the **intersection** (`&`) of what they need and the **union** (`|`) of their errors:

```scala
val tokens: Routes[TokenEndpoint, OAuthError]       = ...
val admin:  Routes[RegistrationService, AdminError] = ...

val app: Routes[TokenEndpoint & RegistrationService, OAuthError | AdminError] = tokens ++ admin
```

- **Why an intersection:** one server runs all the routes, and any of them may be called, so every
  service must be there. `A & B` means "something that is both an A and a B", so it has everything.
  With `A | B`, you could provide only an `A`, and the routes that need a `B` would have nothing to
  work with.
- **Why a union:** a single request fails in only one way, with one route's error. So it is an
  `OAuthError` or an `AdminError`, never both.

## Errors

The second type parameter says how the handlers can fail. A server accepts only routes that fail
with a `Response`, or not at all (`Nothing`). So keep your own error type in the handlers, and turn
it into responses in one place:

```scala
enum OrderError derives CanEqual {
  case NotFound(id: Int)
  case Closed
}

val orders: Routes[Any, OrderError] = Routes(
  Method.GET / "orders" / int("id") -> handler((id: Int, _: Request) => findOrder(id).map(Response.text(_)))
)

def statusOf(error: OrderError): Response = error match { // no `case _`: a new error must get a status
  case OrderError.NotFound(id) => Response.notFound(s"no order $id")
  case OrderError.Closed       => Response.status(Status.Conflict)
}

val served: Routes[Any, Nothing] = orders.handleError(statusOf)
```

If you forget, `Server.serve(orders)` doesn't compile: "Cannot serve routes with unhandled error
type".

| What the handler did | What the caller gets | The way out of aspects | Logged |
|---|---|---|---|
| Succeeded with a `Response` | That response | Runs | No |
| Failed with a `Response` | That response | Runs | No |
| Failed with your own error | It doesn't compile until you handle it | | |
| Crashed (a defect) | An empty 500 | **Skipped** | Yes, as an error |

- A **failure** is an error in the type (`ZIO.fail`). A **defect** is a crash that isn't (`ZIO.die`,
  or an exception thrown in a plain function).
- Failing with a `Response` is a normal way to stop early: `ZIO.fail(Response.badRequest)`.
- The caller of a crash sees nothing of the cause. `ErrorResponseConfig` can add the message or the
  stack trace to the body; keep that for development.

**`sandbox`** turns every failure and crash into a `Response`. For a failure that is an exception it
picks the status by its class: `IllegalArgumentException` is 400, `FileNotFoundException` is 404,
most others are 500. That is a safety net. For errors you expect, `handleError` says what you mean.

## Middleware and aspects

Some work is the same for many routes: checking who calls, logging, adding headers. A middleware
does it once, around the routes:

```scala
val guarded = admin @@ HandlerAspect.basicAuth("ann", password)
```

There are two kinds, and one is a special case of the other: **every `HandlerAspect` is a
`Middleware`, but not every `Middleware` is a `HandlerAspect`.**

```text
┌─────────────────────────────────────────────────────────────────────────┐
│ Middleware:  Routes => Routes                                           │
│ May add routes, or wrap them all. Example: cors adds an OPTIONS route.  │
│ ┌─────────────────────────────────────────────────────────────────────┐ │
│ │ HandlerAspect:  a way in, a way out, or both, around each handler   │ │
│ │ way in:   Request  => Request + context,  or refuse with a Response │ │
│ │ way out:  Response => Response                                      │ │
│ │ May not add routes. Examples: basicAuth, addHeader, requestLogging. │ │
│ └─────────────────────────────────────────────────────────────────────┘ │
└─────────────────────────────────────────────────────────────────────────┘
```

Both are applied with `@@`. The `Middleware` object also has all the constructors of
`HandlerAspect`, so `Middleware.basicAuth` and `HandlerAspect.basicAuth` are the same thing.

### What an aspect does

```text
┌──────────────────────┐    ┌──────────────────────┐    ┌──────────────────────┐
│ way in               │    │ handler              │    │ way out              │
│ Request =>           │ ─► │ runs your code       │ ─► │ Response =>          │
│   Request + Ctx      │    │                      │    │   Response           │
└───────────┬──────────┘    └──────────────────────┘    └──────────────────────┘
            │
            └─► refused: the Response goes straight back, and this way out is skipped
```

- **The way in** can change the request, refuse it, or [pass a value to the
  handler](#aspects-that-give-the-handler-a-value).
- **The way out** can change the response. It can't fail.
- The way out also runs when the handler **fails with a `Response`**.
- The way out **doesn't run when the handler crashes**. See [below](#a-crash-skips-the-way-out).

A `HandlerAspect` can run code before and after the handler, but it doesn't have to do both. You
choose when you [write one](#writing-your-own):

```scala
HandlerAspect.interceptIncomingHandler(...)  // before only
HandlerAspect.interceptOutgoingHandler(...)  // after only
HandlerAspect.interceptHandler(...)(...)     // both
```

An aspect with only one side passes the request or response through unchanged on the other.

### Where an aspect applies

Only to what you put it on:

```scala
open ++ (admin @@ HandlerAspect.basicAuth("ann", password))       // only the admin routes
(open ++ admin) @@ HandlerAspect.requestLogging()                 // all of them
Method.GET / "admin" -> (handler(Response.ok) @@ HandlerAspect.basicAuth("ann", password)) // one handler
```

### Aspects run after the route is chosen

The route is found first; the aspects are wrapped around its handler. So `updatePath` changes the
path the handler sees, not which handler runs:

```scala
Routes(
  Method.GET / "old" -> handler((request: Request) => Response.text(s"old saw ${request.path}")),
  Method.GET / "new" -> handler(Response.text("new"))
) @@ HandlerAspect.updatePath(_ => Path.root / "new")

// GET /old answers "old saw /new"
```

To change the path before a route is chosen, wrap the finished routes in a handler:

```scala
// /v1/users/7 is answered by the route /users/7
users.toHandler.contramap[Request](request => request.path(request.path.drop(2))).toRoutes
```

`drop(2)` removes the slash at the start as well as `v1`. For a fixed prefix, `nest` is simpler.

## The order of aspects

Think of layers around the handler. The outermost sees the request first and the response last:

```text
            ┌───────────────────────────────┐
            │ b                             │
            │   ┌───────────────────────┐   │
            │   │ a                     │   │
 request ─► │   │   ┌───────────────┐   │   │ ─► response
            │   │   │ handler       │   │   │
            │   │   └───────────────┘   │   │
            │   └───────────────────────┘   │
            └───────────────────────────────┘
```

That is `routes @@ a @@ b`. **`@@` and `++` go in opposite directions:**

```text
routes @@ a @@ b               b is outermost: the last one written

  request ──► b in ──► a in ──► handler ──► a out ──► b out ──► response

routes @@ (a ++ b)             a is outermost: the first one written

  request ──► a in ──► b in ──► handler ──► b out ──► a out ──► response
```

Read `@@` as "now wrap all of that". Read `a ++ b` as a list, in the order the request passes
through it.

When one refuses, everything outside it still runs its way out:

```text
routes @@ (a ++ b ++ c)        b refuses

  request ──► a in ──► b in ──┐
                              │  401
  response ◄── a out ◄────────┘

  Never run: c in, handler, c out, b out
```

A good order, from the inside out:

```scala
routes.sandbox                          // 1. a crash becomes a 500 response
  @@ Middleware.timeout(10.seconds)     // 2. a slow handler becomes a 408
  @@ HandlerAspect.requestLogging()     // 3. sees the final status of both
```

### A crash skips the way out

So an aspect that logs or adds headers does nothing for a crashed request: `requestLogging` writes
no line, and a security header is missing from the 500. Put `sandbox` on the routes first, as above.
The crash is then an ordinary `Response` failure, and every aspect sees it.

## The built-in ones

These are aspects unless marked "middleware".

**Who may call**

| Name | What it does | Refuses with |
|---|---|---|
| `basicAuth(user, password)`, `basicAuthZIO(check)` | Checks the `Authorization: Basic` header | 401 |
| `bearerAuth(check)`, `bearerAuthZIO(check)` | Checks the bearer token | 401 |
| `customAuth(check)`, `customAuthZIO(check)` | Your own check of the request | 401, or your choice |
| `customAuthProviding(find)`, `...ZIO` | The same, and gives the handler what it found | 401, or your choice |
| `allow(check)`, `allowZIO(check)` | Lets a request through if the check says so | 403 |

**Changing requests and responses**

| Name | What it does |
|---|---|
| `addHeader`, `addCookie`, `updateHeaders` | Change the headers of the response |
| `updateRequest`, `updatePath`, `updateURL`, `updateMethod` | Change what the handler sees |
| `updateResponse`, `patch`, `status` | Change the response |
| `signCookies(secret)` | Signs the cookies that are sent |
| `redirect(url)`, `redirectTrailingSlash()` | Answer with a redirect |
| `fail(response)`, `failWith(f)` | Always answer with this response |

**Watching**

| Name | What it does |
|---|---|
| `requestLogging()` | One log line per request: method, URL, status, time. The URL includes the query. |
| `debug` | Prints each request and status to the console |
| `runBefore(effect)`, `runAfter(effect)` | Run an effect before or after the handler |
| `Middleware.metrics()` (middleware) | Counts and times requests, labelled with the route pattern |
| `Middleware.logAnnotate(...)` (middleware) | Adds an annotation to every log line of the request |

**Whole application**

| Name | What it does |
|---|---|
| `Middleware.cors(config)` (middleware) | Answers the browser's `OPTIONS` question and adds the CORS headers |
| `Middleware.timeout(duration)` (middleware) | Stops the handler and answers 408 |
| `Middleware.ensureHeader(...)` (middleware) | Adds a request header if it is missing |
| `Middleware.forwardHeaders(...)` (middleware) | Remembers headers, so the client can send them on |
| `Middleware.serveDirectory`, `serveResources` (middleware) | Add a route that serves files |

**Only sometimes:** `when(condition)(aspect)`, `whenHeader(condition)(aspect)` and
`ifRequestThenElse(condition)(ifTrue, ifFalse)` choose per request.

## Writing your own

Take the first line that fits:

| You want to | Use |
|---|---|
| Change every request, or every response | `updateRequest(f)`, `updateResponse(f)` |
| Refuse some requests | `customAuthZIO(check)` or `allowZIO(check)` |
| Give the handler a value | `interceptIncomingHandler(...)` |
| Do something before and after | `interceptHandler(wayIn)(wayOut)` |
| The same, and remember something in between | `interceptHandlerStateful(wayIn)(wayOut)` |
| Add routes, or run the handler inside something else | `new Middleware[Any] { ... }` |

An aspect that remembers the start time:

```scala
val timed: HandlerAspect[Any, Unit] =
  HandlerAspect.interceptHandlerStateful(Handler.fromFunctionZIO[Request] { request =>
    Clock.nanoTime.map(start => (start, (request, ()))) // (what to remember, (the request, the context))
  })(Handler.fromFunctionZIO[(Long, Response)] { (start, response) =>
    Clock.nanoTime.map(end => response.addHeader("X-Took-Millis", ((end - start) / 1000000).toString))
  })
```

The two `()` say that this aspect passes nothing to the handler.

A middleware that adds a route, which no aspect can do:

```scala
val health: Middleware[Any] = new Middleware[Any] {
  def apply[Env1 <: Any, Err](routes: Routes[Env1, Err]): Routes[Env1, Err] =
    routes :+ (Method.GET / "health" -> handler(Response.ok))
}
```

To run the whole handler inside something, such as `ZIO.logAnnotate`, use `routes.transform(handler
=> ...)` in `apply`. An aspect can't do that: its way in is over before the handler starts.

## Aspects that give the handler a value

`HandlerAspect[Env, Ctx]` has two parameters: what the aspect needs, and what it gives. `Unit` means
it gives nothing. This one gives a `Caller`:

```scala
final case class Caller(name: String)

val authenticated: HandlerAspect[Any, Caller] =
  HandlerAspect.interceptIncomingHandler(Handler.fromFunctionZIO[Request] { request =>
    request.headers.get("X-Api-Key") match {
      case Some("key-1") => ZIO.succeed((request, Caller("ann"))) // a real one looks the key up
      case _             => ZIO.fail(Response.unauthorized)
    }
  })

val hello: Routes[Caller, Nothing] = Routes(
  Method.GET / "hello" -> handler { (_: Request) =>
    ZIO.serviceWith[Caller](caller => Response.text(s"hello ${caller.name}"))
  }
)

val served: Routes[Any, Nothing] = hello @@ authenticated
```

```text
┌────────────────────────────────────────────────────────┐
│ GET /hello,  X-Api-Key: key-1                          │
└────────────────────────────────────────────────────────┘
                             │
                             ▼
┌────────────────────────────────────────────────────────┐
│ authenticated:  HandlerAspect[Any, Caller]             │
│ finds the caller, or refuses with 401                  │
└────────────────────────────────────────────────────────┘
                             │  (request, Caller("ann"))
                             ▼
┌────────────────────────────────────────────────────────┐
│ the handler:  needs Caller                             │
│ ZIO.service[Caller] gives Caller("ann")                │
└────────────────────────────────────────────────────────┘
```

`Caller` is in the type of `hello`, and `@@ authenticated` takes it out. **Forget the aspect, and
the program doesn't compile**, because nothing else provides a `Caller`. That is safer than a check
that only refuses, which nobody notices is missing.

When the handlers need other services too, name those between `@@` and the aspect:

```scala
val greeted: Routes[Caller & Greeter, Nothing] = ...

val served: Routes[Greeter, Nothing] = greeted.@@[Greeter](authenticated)
```

Joining two such aspects with `++` gives a pair of their values.

## Services and scopes

**Services** are the first type parameter. Handlers ask for them with `ZIO.service`, and joining
routes joins what they need. You provide them once, next to the server:

```scala
val app: Routes[Users & Orders, Nothing] = userRoutes ++ orderRoutes

Server.serve(app).provide(Server.default, Users.live, Orders.live)
```

The services are built once at startup, not once per request.

**Scopes.** Every request has a scope of its own. What a handler acquires in it is released after
the response has been sent, streamed bodies included. A server doesn't accept routes with `Scope` in
their type; `Handler.scoped` takes it out:

```scala
Method.GET / "report" -> Handler.scoped[Any](handler { (_: Request) =>
  ZIO.acquireRelease(open)(close).map(file => Response(body = Body.fromStreamChunked(file.bytes)))
})
```

It changes only the type. The scope is still the request's.

## The server

`Server` is a service that a layer builds:

```text
┌────────────────────────────────┐   ┌────────────────────────────────┐
│ Server.Config                  │   │ NettyConfig                    │
│ port, limits, TLS, timeouts    │   │ threads, channel type          │
└────────────────────────────────┘   └────────────────────────────────┘
                 │                                    │
                 └──────────────────┬─────────────────┘
                                    ▼
                    ┌────────────────────────────────┐
                    │ Server                         │
                    │ Server.default builds it all   │
                    └────────────────────────────────┘
                                    ▲
                                    │  needed by
                    ┌────────────────────────────────┐
                    │ Server.serve(routes)           │
                    └────────────────────────────────┘
```

| Layer | What you get |
|---|---|
| `Server.default` | Port 8080 and the default settings |
| `Server.defaultWithPort(9000)` | Another port |
| `Server.defaultWith(_.port(9000).enableRequestStreaming)` | Your changes to the settings |
| `Server.configured()` | Settings read with ZIO Config |
| `Server.live` | Settings from a `Server.Config` you provide |

| Method | What it does |
|---|---|
| `Server.serve(routes)` | Starts and never returns. For `run`. |
| `Server.install(routes)` | Starts, and returns the port. For tests, or to do more work after. A second call adds routes. |

The layer alone doesn't listen: the port is opened by the first `serve` or `install`.

### The life of a request

```text
┌──────────────────────────────────────────────────────────────────────────────────────────┐
│ Netty                                                                                    │
│   1  HttpRequestDecoder      reads the request line and the headers                      │
│   2  HttpObjectAggregator    collects the whole body; more than 100 KiB is a 413         │
└──────────────────────────────────────────────────────────────────────────────────────────┘
                                              │  the HTTP request
                                              ▼
┌──────────────────────────────────────────────────────────────────────────────────────────┐
│ zio-http                                                                                 │
│   3  ServerInboundHandler    makes the Request                                           │
│   4  Routes                  finds the route in the tree; none is a 404                  │
└──────────────────────────────────────────────────────────────────────────────────────────┘
                                              │  the Request and its handler
                                              ▼
┌──────────────────────────────────────────────────────────────────────────────────────────┐
│ your code, on a ZIO fiber                                                                │
│   5  aspects, way in         outermost first; one may refuse                             │
│   6  handler                 gives the Response                                          │
│   7  aspects, way out        innermost first                                             │
└──────────────────────────────────────────────────────────────────────────────────────────┘
                                              │  the Response
                                              ▼
┌──────────────────────────────────────────────────────────────────────────────────────────┐
│ zio-http and Netty                                                                       │
│   8  ServerInboundHandler    writes the Response, or streams its body                    │
│   9  the scope closes        what the handler acquired is released                       │
└──────────────────────────────────────────────────────────────────────────────────────────┘
```

Other steps join in when they are turned on: TLS and the idle timeout before step 1, compression
between 1 and 2. With request streaming on, step 2 is left out and the handler reads the body as it
arrives.

### Settings worth knowing

| Setting | Default | Meaning |
|---|---|---|
| Request streaming | Off, 100 KiB | The largest body. More is refused with 413 before the handler runs. |
| `enableRequestStreaming` | | No limit of its own: your handler must set one |
| `maxHeaderSize` | 8192 bytes | More is refused with 431 |
| `idleTimeout` | None | Closes a connection on which nothing arrives. Set one on a public server. |
| `gracefulShutdownTimeout` | 10 seconds | How long shutdown waits for requests being answered |
| `responseCompression` | Off | Compresses the responses |
| `ssl` | None | TLS. Without it the server speaks plain HTTP. |

### The 404 of a server

`Server.install` and `serve` add your routes to an empty `Routes` of the server's own, and joining
with `++` keeps the `notFound` handler of the left side. So **your aspects don't run for a path no
route matches**, although they do when you call the routes without a server. A request id or a
security header is then missing from those 404s.

To answer them yourself, add a route that matches the rest, before the aspects:

```scala
(routes :+ (Method.GET / trailing -> handler((_: Path, _: Request) => Response.notFound))) @@ aspect
```

## Requests, responses and bodies

| To read | Write |
|---|---|
| A query parameter | `request.query[Int]("page")`, an `Either`; or `request.queryParam("page")`, an `Option[String]` |
| A header zio-http knows | `request.header(Header.Accept)`, an `Option`: `None` also when it can't be parsed |
| Any header | `request.headers.get("X-Api-Key")` |
| A cookie | `request.cookie("session")` |
| The body as text or bytes | `request.body.asString`, `request.body.asChunk` |
| The body as it arrives | `request.body.asStream` |
| A form | `request.body.asURLEncodedForm`, `request.body.asMultipartForm` |

| To answer with | Write |
|---|---|
| Text, or JSON you have as text | `Response.text("hi")`, `Response.json(text)` |
| Only a status | `Response.status(Status.NoContent)`, `Response.ok`, `Response.notFound` |
| A stream | `Response(body = Body.fromStreamChunked(bytes))` |
| Server-sent events | `Response.fromServerSentEvents(events)` |
| One more header | `response.addHeader("Cache-Control", "no-store")` |

Requests and responses are immutable: `addHeader` returns a new one.

## The client

`Client` is a service too. It needs no server.

| Call | The body | Needs a `Scope` | Use it for |
|---|---|---|---|
| `Client.batched(request)` | Read whole into memory | No | Ordinary JSON calls |
| `Client.streaming(request)` | Read as it arrives | Yes | Large or endless bodies |

```scala
for {
  response <- Client.batched(Request.get("https://api.example/users/7").addHeader("Accept", "application/json"))
  body     <- response.body.asString
} yield (response.status, body)
```

A 404 or a 500 is a normal result, not a failure. Check the status before you read the body.

**Client aspects** wrap a client as `HandlerAspect` wraps routes: `client @@
ZClientAspect.requestLogging()`, `followRedirects(max)`, `curlLogger()`.
`ZClientAspect.forwardHeaders` sends on the headers that `Middleware.forwardHeaders` remembered,
such as a request id:

```text
caller ──► your server ──► your handler ──► your client ──► the next service
           remembers                        adds
           X-Request-Id                     X-Request-Id
```

**`Client.default` accepts any TLS certificate**, so anyone on the network path can pretend to be
the other server. For real calls build a client that checks it:

```scala
val verifyingClient: Layer[Throwable, Client] =
  (ZLayer.succeed(Client.Config.default.ssl(ClientSSLConfig.FromSystemTrustStore)) ++
    ZLayer.succeed(netty.NettyConfig.defaultWithFastShutdown) ++
    DnsResolver.default) >>> Client.live
```

## WebSocket and Endpoint

**A WebSocket** starts as an ordinary request. The handler answers 101, and the connection then
stays open for messages both ways:

```scala
val echo: WebSocketApp[Any] = Handler.webSocket { channel =>
  channel.receiveAll {
    case ChannelEvent.Read(WebSocketFrame.Text(text)) => channel.send(ChannelEvent.Read(WebSocketFrame.text(text)))
    case _                                            => ZIO.unit
  }
}

Routes(Method.GET / "echo" -> handler(echo.toResponse))
```

**`Endpoint`** describes a route as data: what goes in, what comes out, how it fails. From one
description you get the route, a client and an OpenAPI document. zio-http then reads the input and
writes the output for you:

```scala
import zio.http.codec.PathCodec
import zio.http.endpoint.Endpoint

val getUser = Endpoint(Method.GET / "users" / PathCodec.int("id"))
  .out[String]
  .outError[String](Status.NotFound)

Routes(getUser.implement(id => if (id == 1) ZIO.succeed("ann") else ZIO.fail(s"no user $id")))
```

`implement` gives an ordinary `Route`, so aspects work on it as on any other. Use `Endpoint` when
you want the document or the client. For a few routes, or when a standard fixes every byte,
`handler` is simpler.

## Testing

| What you test | How |
|---|---|
| Routes, aspects and errors | `ZIO.scoped(routes.runZIO(request))`: no server, no port |
| Code that calls another service | `TestClient.layer`, and `TestClient.addRoutes(routes)` to say what it answers |
| Limits, TLS, 404s of the server | A real one: `Server.defaultWith(_.onAnyOpenPort)` and `Server.install(routes)` |

```scala
test("photo of a user") {
  for {
    response <- ZIO.scoped(users.runZIO(Request.get(URL.root / "users" / "7" / "photo")))
    body     <- response.body.asString
  } yield assertTrue(body == "photo of 7")
}
```

`TestClient` is in `zio-http-testkit`.

## A complete example

It uses the pieces from above:

```scala
object Main extends ZIOAppDefault {

  // Caller comes from the aspect. Greeter stays, and is provided below.
  private val api: Routes[Greeter, Nothing] = greeted.@@[Greeter](authenticated)

  private val app: Routes[Greeter, Nothing] =
    (api ++ orders.handleError(statusOf)).sandbox // a crash is a response from here on
      @@ Middleware.timeout(10.seconds)           // 408
      @@ HandlerAspect.requestLogging()           // logs the 408s and 500s too
      @@ health                                   // added last: no log line per health check

  def run = Server.serve(app).provide(Server.defaultWithPort(8080), Greeter.live)
}
```

What `GET /hello` passes through:

1. The server reads the request and finds the route `/hello`.
2. `requestLogging` notes the time.
3. `timeout` starts its clock.
4. `authenticated` finds the caller, or refuses with 401.
5. The handler asks `Greeter` for the text.
6. `requestLogging` writes its line, with the status and the time.
7. The server sends the response and closes the request's scope.

## Pitfalls

| Mistake | What happens | Instead |
|---|---|---|
| Reading `@@ a @@ b` as "first a, then b" | b sees the request first | [The order of aspects](#the-order-of-aspects) |
| Logging or headers without `sandbox` | Nothing for requests that crash | `routes.sandbox @@ ...` |
| Counting on an aspect for unknown paths | The server's own 404 has no headers | [A `trailing` route](#the-404-of-a-server) |
| `updatePath` to send a request to another route | The first route still runs | [Wrap the finished routes](#aspects-run-after-the-route-is-chosen) |
| Expecting 400 for `/users/abc` | 404 | `string("id")`, and check it in the handler |
| An authentication aspect that only refuses | Leaving it out still compiles | [Give the handler a value](#aspects-that-give-the-handler-a-value) |
| `Client.default` for real calls | Any certificate is accepted | [`verifyingClient`](#the-client) |
| `enableRequestStreaming` without a limit | A caller can fill the memory | Take at most n bytes from `body.asStream` |
| `requestLogging` with secrets in the query | They end up in the logs | Send them in a header or the body |

## In this project

| File | What it shows |
|---|---|
| [AuthorizationServerRoutes.scala][routes] | Two routes, with the token endpoint as a service. Every OAuth error becomes a response in one function. It takes at most `maxBodyBytes` from the body, so it is also safe with request streaming on. |
| [RequestIdMiddleware.scala][request-id] | A `Middleware`, not an aspect: it runs the handler inside `ZIO.logAnnotate`, also answers when the handler crashes, and adds `trailing` routes so that a server's 404 has an id. |
| [RequestIdMiddlewareSpec.scala][request-id-spec] | Testing a middleware without a server. |

More: the [zio-http documentation][docs] and its [source code][zio-http].

[zio-http]: https://github.com/zio/zio-http
[docs]: https://zio.dev/zio-http/
[routes]: ../modules/zio/src/main/scala/wag/server/http/AuthorizationServerRoutes.scala
[request-id]: ../modules/zio/src/main/scala/wag/server/http/RequestIdMiddleware.scala
[request-id-spec]: ../modules/zio/src/test/scala/wag/server/http/RequestIdMiddlewareSpec.scala
