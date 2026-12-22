package wag

import zio.*
import zio.http.*
import zio.http.codec.PathCodec
import zio.http.endpoint.Endpoint
import zio.test.{Spec, TestAspect, ZIOSpecDefault, ZTestLogger, assertTrue}

/** Checks what docs/zio-http-explained.md says about zio-http, and compiles its examples. */
object ZioHttpGuideSpec extends ZIOSpecDefault {

  private def get(path: String): Request = Request.get(URL.decode(path).fold(throw _, identity))

  /** What `routes` answers, without a server. */
  private def ask[R](routes: Routes[R, Response], request: Request): URIO[R, Response] =
    ZIO.scoped[R](routes.runZIO(request))

  private def bodyOf[R](routes: Routes[R, Response], path: String): RIO[R, String] =
    ask(routes, get(path)).flatMap(_.body.asString)

  private def codeOf[R](routes: Routes[R, Response], path: String): URIO[R, Int] =
    ask(routes, get(path)).map(_.status.code)

  type Events = Ref[Chunk[String]]

  /** Notes when a request and a response pass through it. */
  private def traced(name: String, events: Events): HandlerAspect[Any, Unit] =
    HandlerAspect.interceptHandler(
      Handler.fromFunctionZIO[Request](request => events.update(_ :+ s"$name in").as((request, ())))
    )(
      Handler.fromFunctionZIO[Response](response => events.update(_ :+ s"$name out").as(response))
    )

  /** The same, and refuses every request. */
  private def refusing(name: String, events: Events): HandlerAspect[Any, Unit] =
    HandlerAspect.interceptHandler(
      Handler.fromFunctionZIO[Request](_ =>
        events.update(_ :+ s"$name refuses") *> ZIO.fail[Response](Response.unauthorized)
      )
    )(
      Handler.fromFunctionZIO[Response](response => events.update(_ :+ s"$name out").as(response))
    )

  private def order(build: (Events, Routes[Any, Nothing]) => Routes[Any, Nothing]): UIO[List[String]] =
    for {
      events <- Ref.make(Chunk.empty[String])
      routes = Routes(Method.GET / "x" -> handler(events.update(_ :+ "handler").as(Response.ok)))
      _      <- ask(build(events, routes), get("/x"))
      result <- events.get
    } yield result.toList

  // ---- Handlers and routes

  private val users: Routes[Any, Nothing] = Routes(
    Method.GET / "users"                              -> handler(Response.text("all")),
    Method.GET / "users" / int("id")                  -> handler((id: Int, _: Request) => Response.text(s"user $id")),
    Method.GET / "users" / "me"                       -> handler(Response.text("me")),
    Method.GET / "users" / int("id") / string("part") -> handler { (id: Int, part: String, _: Request) =>
      Response.text(s"$part of $id")
    }
  )

  private val routing = suite("routes")(
    test("path parameters come first, in order, and the request last") {
      bodyOf(users, "/users/7/photo").map(body => assertTrue(body == "photo of 7"))
    },
    test("a literal segment wins over a parameter, whatever the order") {
      val texts = Routes(
        Method.GET / "u" / string("id") -> handler((id: String, _: Request) => Response.text(s"user $id")),
        Method.GET / "u" / "me"         -> handler(Response.text("me"))
      )
      for {
        me    <- bodyOf(texts, "/u/me")
        other <- bodyOf(texts, "/u/ann")
      } yield assertTrue(me == "me", other == "user ann")
    },
    test("a segment of the wrong type is a 404, not a 400; so is another method") {
      for {
        word   <- codeOf(users, "/users/abc")
        method <- ask(users, Request.post(URL.root / "users", Body.empty))
      } yield assertTrue(word == 404, method.status.code == 404)
    },
    test("a trailing slash") {
      codeOf(users, "/users/").map(code => assertTrue(code == 200))
    },
    test("trailing is used when nothing else matches") {
      val files = Routes(
        Method.GET / "files" / trailing -> handler((rest: Path, _: Request) => Response.text(s"rest $rest")),
        Method.GET / "files" / "index"  -> handler(Response.text("index"))
      )
      for {
        index <- bodyOf(files, "/files/index")
        deep  <- bodyOf(files, "/files/a/b")
      } yield assertTrue(index == "index", deep == "rest a/b")
    },
    test("of two routes with the same pattern the last wins, and a warning is logged") {
      val twice = Routes(Method.GET / "x" -> handler(Response.text("1"))) ++
        Routes(Method.GET / "x" -> handler(Response.text("2")))
      for {
        body <- bodyOf(twice, "/x")
        logs <- ZTestLogger.logOutput
      } yield assertTrue(body == "2", logs.exists(_.message().startsWith("Duplicate routes detected")))
    },
    test("nest puts a prefix in front") {
      bodyOf(users.nest("v1"), "/v1/users/7").map(body => assertTrue(body == "user 7"))
    },
    test("a HEAD request is not answered by a GET route") {
      ask(users, Request.head(URL.root / "users")).map(r => assertTrue(r.status.code == 404))
    }
  )

  // ---- Errors

  enum OrderError derives CanEqual {
    case NotFound(id: Int)
    case Closed
  }

  private def findOrder(id: Int): IO[OrderError, String] =
    if (id == 1) ZIO.succeed("order 1")
    else if (id == 2) ZIO.fail(OrderError.Closed)
    else ZIO.fail(OrderError.NotFound(id))

  private val orders: Routes[Any, OrderError] = Routes(
    Method.GET / "orders" / int("id") -> handler((id: Int, _: Request) => findOrder(id).map(Response.text(_)))
  )

  private def statusOf(error: OrderError): Response = error match {
    case OrderError.NotFound(id) => Response.notFound(s"no order $id")
    case OrderError.Closed       => Response.status(Status.Conflict)
  }

  private val errors = suite("errors")(
    test("handleError turns each error into a response, and the type becomes Nothing") {
      val served: Routes[Any, Nothing] = orders.handleError(statusOf)
      ZIO
        .foreach(List(1, 2, 3))(id => codeOf(served, s"/orders/$id"))
        .map(codes => assertTrue(codes == List(200, 409, 404)))
    },
    test("a defect becomes an empty 500, and is logged") {
      val crash = Routes(Method.GET / "x" -> handler(ZIO.dieMessage("secret").as(Response.ok)))
      for {
        response <- ask(crash, get("/x"))
        body     <- response.body.asString
        logs     <- ZTestLogger.logOutput
      } yield assertTrue(
        response.status.code == 500,
        body.isEmpty,
        logs.exists(_.message() == "Unhandled exception in request handler")
      )
    },
    test("sandbox picks the status from the class of a typed failure") {
      def failing(error: Throwable) = Routes(Method.GET / "x" -> handler(ZIO.fail(error).as(Response.ok))).sandbox
      for {
        argument <- codeOf(failing(IllegalArgumentException("no")), "/x")
        other    <- codeOf(failing(RuntimeException("no")), "/x")
      } yield assertTrue(argument == 400, other == 500)
    }
  )

  // ---- Aspects

  private val wrapping = suite("aspects")(
    test("@@ @@: the last one written is outermost") {
      order((e, routes) => routes @@ traced("a", e) @@ traced("b", e))
        .map(seen => assertTrue(seen == List("b in", "a in", "handler", "a out", "b out")))
    },
    test("++: the first one written is outermost") {
      order((e, routes) => routes @@ (traced("a", e) ++ traced("b", e)))
        .map(seen => assertTrue(seen == List("a in", "b in", "handler", "b out", "a out")))
    },
    test("++ of plain middlewares has the same order") {
      order((e, routes) => routes @@ ((traced("a", e): Middleware[Any]) ++ traced("b", e)))
        .map(seen => assertTrue(seen == List("a in", "b in", "handler", "b out", "a out")))
    },
    test("an aspect that refuses skips its own way out, not that of the ones outside it") {
      for {
        joined  <- order((e, routes) => routes @@ (traced("a", e) ++ refusing("b", e) ++ traced("c", e)))
        applied <- order((e, routes) => routes @@ traced("c", e) @@ refusing("b", e) @@ traced("a", e))
      } yield assertTrue(joined == List("a in", "b refuses", "a out"), applied == joined)
    },
    test("a failure that is a response passes through the way out, a defect does not") {
      def outcome(work: IO[Response, Response]) =
        for {
          events <- Ref.make(Chunk.empty[String])
          routes = Routes(Method.GET / "x" -> handler(work)) @@ traced("a", events) @@
            HandlerAspect.addHeader("X-Seen", "yes")
          response <- ask(routes, get("/x"))
          seen     <- events.get
        } yield (response.status.code, response.headers.get("X-Seen"), seen.toList)
      for {
        failed  <- outcome(ZIO.fail(Response.badRequest))
        crashed <- outcome(ZIO.dieMessage("boom"))
      } yield assertTrue(
        failed == (400, Some("yes"), List("a in", "a out")),
        crashed == (500, None, List("a in"))
      )
    },
    test("aspects run after the route is chosen, so changing the path does not change the route") {
      val routes = Routes(
        Method.GET / "old" -> handler((request: Request) => Response.text(s"old saw ${request.path}")),
        Method.GET / "new" -> handler(Response.text("new"))
      ) @@ HandlerAspect.updatePath(_ => Path.root / "new")
      bodyOf(routes, "/old").map(body => assertTrue(body == "old saw /new"))
    },
    test("an aspect applies only to the routes it is put on, and to their 404") {
      val open    = Routes(Method.GET / "open" -> handler(Response.ok))
      val guarded = Routes(Method.GET / "admin" -> handler(Response.ok)) @@ HandlerAspect.basicAuth("ann", "pw")
      for {
        openFirst    <- ZIO.foreach(List("/open", "/admin", "/none"))(codeOf(open ++ guarded, _))
        guardedFirst <- ZIO.foreach(List("/open", "/admin", "/none"))(codeOf(guarded ++ open, _))
      } yield assertTrue(openFirst == List(200, 401, 404), guardedFirst == List(200, 401, 401))
    },
    test("cors answers OPTIONS on every path") {
      val request = Request
        .options(URL.root / "x")
        .addHeader("Origin", "https://app.example")
        .addHeader("Access-Control-Request-Method", "GET")
      val routes = Routes(Method.GET / "x" -> handler(Response.ok))
      for {
        without <- ask(routes, request)
        preflight = routes @@ Middleware.cors
        answered <- ask(preflight, request)
        other    <- ask(preflight, get("/x").addHeader("Origin", "https://app.example"))
      } yield assertTrue(
        without.status.code == 404,
        answered.status.code == 204,
        other.headers.get("Access-Control-Allow-Origin") == Some("https://app.example")
      )
    },
    test("timeout answers 408") {
      val slow = Routes(Method.GET / "x" -> handler(ZIO.never.as(Response.ok))) @@ Middleware.timeout(50.millis)
      codeOf(slow, "/x").map(code => assertTrue(code == 408))
    } @@ TestAspect.withLiveClock
  )

  // ---- Your own aspects and middlewares

  /** Reports in a header how long the handler took. The start time goes from the way in to the way out. */
  private val timed: HandlerAspect[Any, Unit] =
    HandlerAspect.interceptHandlerStateful(Handler.fromFunctionZIO[Request] { request =>
      Clock.nanoTime.map(start => (start, (request, ())))
    })(Handler.fromFunctionZIO[(Long, Response)] { (start, response) =>
      Clock.nanoTime.map(end => response.addHeader("X-Took-Millis", ((end - start) / 1000000).toString))
    })

  /** Adds a route, which no aspect can do. */
  private val health: Middleware[Any] = new Middleware[Any] {
    def apply[Env1 <: Any, Err](routes: Routes[Env1, Err]): Routes[Env1, Err] =
      routes :+ (Method.GET / "health" -> handler(Response.ok))
  }

  private val crashing = Routes(Method.GET / "x" -> handler(ZIO.dieMessage("boom").as(Response.ok)))

  private val custom = suite("your own")(
    test("an aspect with state") {
      ask(users @@ timed, get("/users")).map(r => assertTrue(r.headers.get("X-Took-Millis").exists(_.toLong >= 0)))
    },
    test("a middleware that adds a route") {
      codeOf(users @@ health, "/health").map(code => assertTrue(code == 200))
    },
    test("an aspect on one handler") {
      val routes = Routes(
        Method.GET / "admin" -> (handler(Response.ok) @@ HandlerAspect.basicAuth("ann", "pw")),
        Method.GET / "open"  -> handler(Response.ok)
      )
      codeOf(routes, "/admin").zip(codeOf(routes, "/open")).map(codes => assertTrue(codes == (401, 200)))
    },
    test("requestLogging says nothing about a crash, unless sandbox comes first") {
      def served = ZTestLogger.logOutput.map(_.count(_.message() == "Http request served"))
      for {
        _      <- ask(crashing @@ HandlerAspect.requestLogging(), get("/x"))
        before <- served
        after  <- ask(crashing.sandbox @@ HandlerAspect.requestLogging(), get("/x"))
        total  <- served
      } yield assertTrue(before == 0, after.status.code == 500, total == 1)
    },
    test("to change the path before the route is chosen, wrap the finished routes") {
      val versioned: Routes[Any, Nothing] =
        users.toHandler.contramap[Request](request => request.path(request.path.drop(2))).toRoutes
      bodyOf(versioned, "/v1/users/7").map(body => assertTrue(body == "user 7"))
    },
    test("routes with an error of their own, or a handler that needs a Scope, are not served") {
      val typed = scala.compiletime.testing.typeCheckErrors("Server.serve(orders)")
      val scope = scala.compiletime.testing.typeCheckErrors(
        "Server.serve(Routes(Method.GET / \"x\" -> handler(ZIO.scope.as(Response.ok))))"
      )
      assertTrue(
        typed.exists(_.message.contains("Cannot serve routes with unhandled error type")),
        scope.exists(_.message.contains("contains a zio.Scope"))
      )
    }
  )

  // ---- An aspect that hands a value to the handlers

  final case class Caller(name: String)

  private val authenticated: HandlerAspect[Any, Caller] =
    HandlerAspect.interceptIncomingHandler(Handler.fromFunctionZIO[Request] { request =>
      request.headers.get("X-Api-Key") match {
        case Some("key-1") => ZIO.succeed((request, Caller("ann")))
        case _             => ZIO.fail(Response.unauthorized)
      }
    })

  private trait Greeter {
    def greet(name: String): UIO[String]
  }

  private object Greeter {
    val live: ULayer[Greeter] = ZLayer.succeed(name => ZIO.succeed(s"hello $name"))
  }

  private val hello: Routes[Caller, Nothing] = Routes(
    Method.GET / "hello" -> handler { (_: Request) =>
      ZIO.serviceWith[Caller](caller => Response.text(s"hello ${caller.name}"))
    }
  )

  private val greeted: Routes[Caller & Greeter, Nothing] = Routes(
    Method.GET / "hello" -> handler { (_: Request) =>
      for {
        caller <- ZIO.service[Caller]
        text   <- ZIO.serviceWithZIO[Greeter](_.greet(caller.name))
      } yield Response.text(text)
    }
  )

  private val context = suite("context")(
    test("the handler reads what the aspect found, and Caller is gone from the type") {
      val served: Routes[Any, Nothing] = hello @@ authenticated
      for {
        known   <- ask(served, get("/hello").addHeader("X-Api-Key", "key-1")).flatMap(_.body.asString)
        unknown <- codeOf(served, "/hello")
      } yield assertTrue(known == "hello ann", unknown == 401)
    },
    test("the services the handlers need as well are named between @@ and the aspect") {
      val served: Routes[Greeter, Nothing] = greeted.@@[Greeter](authenticated)
      ask(served, get("/hello").addHeader("X-Api-Key", "key-1"))
        .flatMap(_.body.asString)
        .map(body => assertTrue(body == "hello ann"))
        .provide(Greeter.live)
    }
  )

  // ---- The complete example at the end of the guide

  private object Main {
    private val api: Routes[Greeter, Nothing] = greeted.@@[Greeter](authenticated)

    private val app: Routes[Greeter, Nothing] =
      (api ++ orders.handleError(statusOf)).sandbox
        @@ Middleware.timeout(10.seconds)
        @@ HandlerAspect.requestLogging()
        @@ health

    def run(port: Int): Task[Nothing] = Server.serve(app).provide(Server.defaultWithPort(port), Greeter.live)
  }

  private val verifyingClient: Layer[Throwable, Client] =
    (ZLayer.succeed(Client.Config.default.ssl(ClientSSLConfig.FromSystemTrustStore)) ++
      ZLayer.succeed(netty.NettyConfig.defaultWithFastShutdown) ++
      DnsResolver.default) >>> Client.live

  private val complete = suite("the complete example")(
    test("starts and answers") {
      for {
        port  <- ZIO.attemptBlocking(scala.util.Using.resource(java.net.ServerSocket(0))(_.getLocalPort))
        fiber <- Main.run(port).fork
        code  <- Client
          .batched(get(s"http://localhost:$port/health"))
          .map(_.status.code)
          .retry(Schedule.spaced(100.millis) && Schedule.recurs(50))
        _ <- fiber.interrupt
      } yield assertTrue(code == 200)
    }.provide(verifyingClient)
  ) @@ TestAspect.withLiveClock

  // ---- With a real server

  private val realServer: ZLayer[Any, Throwable, Server & Client] =
    Server.defaultWith(_.onAnyOpenPort) ++ Client.default // plain http to this machine: no certificate to check

  private def fetch(port: Int, path: String): ZIO[Client, Throwable, (Int, String)] =
    for {
      response <- Client.batched(get(s"http://localhost:$port$path"))
      body     <- response.body.asString
    } yield (response.status.code, body)

  private val server = suite("a real server")(
    test("a handler's scope is closed after the response is sent, a stream included") {
      for {
        closed <- Ref.make(false)
        routes = Routes(
          Method.GET / "x" -> Handler.scoped[Any](handler { (_: Request) =>
            ZIO
              .acquireRelease(ZIO.unit)(_ => closed.set(true))
              .as(
                Response(body =
                  Body.fromCharSequenceStreamChunked(
                    zio.stream.ZStream.fromZIO(ZIO.sleep(50.millis) *> closed.get.map(c => s"closed: $c"))
                  )
                )
              )
          })
        )
        port   <- Server.install(routes)
        answer <- fetch(port, "/x")
        _      <- closed.get.repeatUntil(identity).timeoutFail(RuntimeException("never closed"))(5.seconds)
      } yield assertTrue(answer == (200, "closed: false"))
    },
    test("the server keeps its own 404, not the one of the routes") {
      val routes = Routes(Method.GET / "x" -> handler(Response.ok)) @@ HandlerAspect.addHeader("X-Seen", "yes")
      for {
        direct    <- ask(routes, get("/none"))
        port      <- Server.install(routes)
        installed <- Client.batched(get(s"http://localhost:$port/none"))
        found     <- Client.batched(get(s"http://localhost:$port/x"))
      } yield assertTrue(
        direct.headers.get("X-Seen") == Some("yes"),
        installed.status.code == 404,
        installed.headers.get("X-Seen") == None,
        found.headers.get("X-Seen") == Some("yes")
      )
    },
    test("a trailing route gives the 404 of a server the aspects") {
      val routes = Routes(Method.GET / "x" -> handler(Response.ok))
      val caught = (routes :+ (Method.GET / trailing -> handler((_: Path, _: Request) => Response.notFound))) @@
        HandlerAspect.addHeader("X-Seen", "yes")
      for {
        port     <- Server.install(caught)
        response <- Client.batched(get(s"http://localhost:$port/none/at/all"))
      } yield assertTrue(response.status.code == 404, response.headers.get("X-Seen") == Some("yes"))
    },
    test("a second install adds routes to the same server") {
      for {
        first  <- Server.install(Routes(Method.GET / "a" -> handler(Response.text("a"))))
        second <- Server.install(Routes(Method.GET / "b" -> handler(Response.text("b"))))
        a      <- fetch(first, "/a")
        b      <- fetch(first, "/b")
      } yield assertTrue(first == second, a == (200, "a"), b == (200, "b"))
    },
    test("a body over the limit is refused before the handler runs") {
      for {
        ran      <- Ref.make(false)
        port     <- Server.install(Routes(Method.POST / "x" -> handler(ran.set(true).as(Response.ok))))
        response <- Client.batched(
          Request.post(s"http://localhost:$port/x", Body.fromChunk(Chunk.fill(200 * 1024)(0.toByte)))
        )
        started <- ran.get
      } yield assertTrue(response.status.code == 413, !started)
    }
  ).provide(realServer) @@ TestAspect.withLiveClock @@ TestAspect.timeout(60.seconds)

  // ---- WebSocket, Endpoint, TestClient

  private val echo: WebSocketApp[Any] = Handler.webSocket { channel =>
    channel.receiveAll {
      case ChannelEvent.Read(WebSocketFrame.Text(text)) => channel.send(ChannelEvent.Read(WebSocketFrame.text(text)))
      case _                                            => ZIO.unit
    }
  }

  private val getUser = Endpoint(Method.GET / "users" / PathCodec.int("id"))
    .out[String]
    .outError[String](Status.NotFound)

  private val others = suite("other parts")(
    test("reading a request") {
      val request = get("/x?page=2").addHeader("X-Api-Key", "key-1").addHeader("Cookie", "session=abc")
      assertTrue(
        request.query[Int]("page") == Right(2),
        request.queryParam("page") == Some("2"),
        request.headers.get("X-Api-Key") == Some("key-1"),
        request.cookie("session").map(_.content) == Some("abc"),
        request.header(Header.Accept).isEmpty
      )
    },
    test("a WebSocket is a handler that answers 101") {
      codeOf(Routes(Method.GET / "echo" -> handler(echo.toResponse)), "/echo")
        .map(code => assertTrue(code == 101))
    },
    test("an endpoint becomes an ordinary route") {
      val routes: Routes[Any, Nothing] =
        Routes(getUser.implement(id => if (id == 1) ZIO.succeed("ann") else ZIO.fail(s"no user $id")))
      for {
        found   <- ask(routes, get("/users/1"))
        body    <- found.body.asString
        missing <- codeOf(routes, "/users/2")
      } yield assertTrue(found.status.code == 200, body.contains("ann"), missing == 404)
    },
    test("TestClient answers from routes") {
      for {
        _        <- TestClient.addRoutes(users)
        response <- Client.batched(get("/users/7"))
        body     <- response.body.asString
      } yield assertTrue(body == "user 7")
    }.provide(TestClient.layer)
  )

  def spec: Spec[Any, Any] =
    suite("zio-http guide")(routing, errors, wrapping, custom, context, complete, server, others)
}
