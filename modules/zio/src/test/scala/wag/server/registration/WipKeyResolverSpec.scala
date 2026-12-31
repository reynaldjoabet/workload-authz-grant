package wag.server.registration

import com.nimbusds.jose.jwk.JWKSet
import scala.concurrent.duration.{HOURS, SECONDS}
import scala.jdk.CollectionConverters.*
import zio.http.{Body, Client, Handler, Headers, Method, Response, Routes, Status, TestClient, handler}
import zio.stream.ZStream
import zio.test.{Spec, TestClock, ZIOSpecDefault, ZTestLogger, assertTrue}
import zio.{Duration, Exit, LogLevel, Promise, Ref, Scope, ULayer, ZIO, ZLayer, durationInt}

import wag.model.*
import wag.server.token.TokenEndpoint
import wag.server.validation.WagError
import wag.testkit.Fixtures.*
import wag.testkit.ZioFixtures.*

object WipKeyResolverSpec extends ZIOSpecDefault {

  private val byMetadata = acmeRegistration.copy(keySource = KeySource.IssuerMetadata)
  private val byUrl      =
    acmeRegistration.copy(keySource = KeySource.JwksUrl(HttpsUrl("https://acme.agents.platform.example/jwks")))

  private val noCache = WipKeyFetchConfig(
    ttl = PositiveDuration(0, SECONDS),
    minRefreshInterval = PositiveDuration(0, SECONDS)
  )

  /** Metadata documents of a fake WIP. */
  private def metadata(issuer: String = wipIssuer.value, oidcOnly: Boolean = false): Routes[Any, Response] = {
    val document =
      Handler.succeed(Response.json(s"""{"issuer":"$issuer","jwks_uri":"${wipIssuer.value}/jwks","x":["y"]}"""))
    val oidc = Routes(Method.GET / ".well-known" / "openid-configuration" -> document)
    if (oidcOnly) oidc else oidc ++ Routes(Method.GET / ".well-known" / "oauth-authorization-server" -> document)
  }

  /** A JWK Set URL that counts its requests, and answers with `status` (the keys when it is 200). */
  private final class Jwks(keys: Ref[JWKSet], status: Ref[Int], count: Ref[Int], delay: Duration) {
    val routes: Routes[Any, Response] = Routes(Method.GET / "jwks" -> handler {
      for {
        _    <- count.update(_ + 1)
        _    <- ZIO.sleep(delay)
        code <- status.get
        set  <- keys.get
      } yield if (code == 200) Response.json(set.toString) else Response.status(Status.fromInt(code))
    })
    def publish(set: JWKSet): ZIO[Any, Nothing, Unit] = keys.set(set)
    def answer(code: Int): ZIO[Any, Nothing, Unit]    = status.set(code)
    def requests: ZIO[Any, Nothing, Int]              = count.get
  }

  /** Starts the fake WIP that the client of this test talks to. */
  private def platform(
      set: JWKSet = jwks(wipKey),
      delay: Duration = Duration.Zero,
      documents: Routes[Any, Response] = metadata()
  ): ZIO[TestClient, Nothing, Jwks] =
    for {
      keys   <- Ref.make(set)
      status <- Ref.make(200)
      count  <- Ref.make(0)
      server = Jwks(keys, status, count, delay)
      _ <- TestClient.addRoutes(documents ++ server.routes)
    } yield server

  private type Env = TestClient & Client & WipKeyResolver & TokenEndpoint

  private def env(config: WipKeyFetchConfig = WipKeyFetchConfig.Default): ULayer[Env] = {
    val resolver: ULayer[TestClient & Client & WipKeyResolver] =
      ZLayer.make[TestClient & Client & WipKeyResolver](
        TestClient.layer,
        ZLayer.succeed(config),
        WipKeyResolver.http
      )
    resolver.flatMap { built =>
      ZLayer.succeedEnvironment(built) ++
        endpoint(registrations = WipRegistrations.unsafe(byMetadata), keys = ZLayer.succeed(built.get[WipKeyResolver]))
    }
  }

  private def keysOf(reg: wag.server.registration.WipRegistration) =
    ZIO.serviceWithZIO[WipKeyResolver](_.keysFor(reg)).either

  private def reasonOf(result: Either[WagError.KeysUnavailable, VerificationKeys]): String =
    result.fold(_.reason, _ => "")

  private val discovery = suite("discovery")(
    test("keys are found through issuer metadata and jwks_uri") {
      platform() *> trade().map(t => assertTrue(t.scope.nonEmpty))
    }.provide(env()),
    test("OIDC discovery is used when there is no RFC 8414 metadata") {
      platform(documents = metadata(oidcOnly = true)) *> trade().map(t => assertTrue(t.scope.nonEmpty))
    }.provide(env()),
    test("metadata whose issuer differs from the registered one is not used, and the caller is not told why") {
      for {
        _        <- platform(documents = metadata(issuer = "https://elsewhere.example"))
        traded   <- trade().either
        resolved <- keysOf(byMetadata)
      } yield failsWith(traded, "temporarily_unavailable") &&
        assertTrue(
          reasonOf(resolved).contains("differs"),
          !traded.left.toOption.exists(_.description.contains("elsewhere"))
        )
    }.provide(env())
  )

  private val rotation = suite("rotation")(
    test("a rotated key is picked up without admin action, once minRefreshInterval has passed") {
      val newKey = ecKey("key-2026-11")
      for {
        server  <- platform()
        before  <- trade()
        _       <- server.publish(jwks(newKey)) // the Platform rotates; the AS has the old set cached
        tooSoon <- trade(from = wip(key = newKey)).either
        _       <- TestClock.adjust(31.seconds)
        after   <- trade(from = wip(key = newKey))
        n       <- server.requests
      } yield assertTrue(before.scope.nonEmpty, after.scope.nonEmpty, n == 2) &&
        failsWith(tooSoon, "invalid_grant", "no registered key")
    }.provide(env()),
    test("a weak RSA key in a fetched set is ignored, and the other keys still work") {
      platform(JWKSet(List(rsaKey("weak", 1024), wipKey.toPublicJWK).asJava)) *>
        trade().map(t => assertTrue(t.scope.nonEmpty))
    }.provide(env()),
    test("a set with nothing but weak keys is refused") {
      platform(JWKSet(rsaKey("weak", 1024))) *> trade().either.map(failsWith(_, "temporarily_unavailable"))
    }.provide(env())
  )

  private val limits = suite("limits")(
    test("a response over maxBodyBytes is refused, without reading the rest of it") {
      val limit = WipKeyFetchConfig.Default.maxBodyBytes
      for {
        read <- Ref.make(0)
        endless = ZStream.repeat(' '.toByte).rechunk(1024).mapChunksZIO(c => read.update(_ + c.size).as(c))
        _ <- TestClient.addRoutes(
          Routes(
            Method.GET / "jwks" ->
              Handler.succeed(Response(Status.Ok, Headers.empty, Body.fromStreamChunked(endless)))
          )
        )
        result <- keysOf(byUrl)
        n      <- read.get
      } yield assertTrue(reasonOf(result).contains("too large"), n <= limit + 1024)
    }.provide(env()),
    test("requests that find the keys out of date share one fetch") {
      for {
        server <- platform(delay = 50.millis)
        fibers <- ZIO.foreach(List.fill(20)(()))(_ => keysOf(byUrl).fork)
        _      <- TestClock.adjust(1.second)
        all    <- ZIO.foreach(fibers)(_.join)
        n      <- server.requests
      } yield assertTrue(all.forall(_.isRight), n == 1)
    }.provide(env()),
    test("a WIP that does not answer times out") {
      for {
        _      <- platform(delay = 1.hour)
        fiber  <- keysOf(byUrl).fork
        _      <- TestClock.adjust(5.seconds)
        result <- fiber.join
      } yield assertTrue(reasonOf(result).contains("timed out"))
    }.provide(env()),
    test("interrupting the first caller keeps the fetch shared until it completes") {
      for {
        server <- platform(delay = 2.seconds)
        first  <- keysOf(byUrl).fork
        _      <- TestClock.adjust(1.second)
        _      <- first.interrupt
        second <- keysOf(byUrl).fork
        _      <- TestClock.adjust(3.seconds)
        result <- second.join
        count  <- server.requests
      } yield assertTrue(result.isRight, count == 1)
    }.provide(env()),
    test("a fetch still running when the layer is released is stopped") {
      for {
        started <- Promise.make[Nothing, Unit]
        stopped <- Promise.make[Nothing, Unit]
        client  <- ZIO.service[TestClient]
        _       <- client.setFallbackHandler(_ => (started.succeed(()) *> ZIO.never).onInterrupt(stopped.succeed(())))
        fetches <- Scope.make
        built   <- (ZLayer.succeed(WipKeyFetchConfig.Default) >>> WipKeyResolver.http).build(fetches)
        caller  <- built.get[WipKeyResolver].keysFor(byUrl).fork
        _       <- started.await
        _       <- fetches.close(Exit.unit)
        _       <- stopped.await
        result  <- caller.await
      } yield assertTrue(result.isFailure)
    }.provide(env()),
    test("the timeout does not wait for the client to clean up") {
      for {
        cleaned <- Promise.make[Nothing, Unit]
        client  <- ZIO.service[TestClient]
        _       <- client.setFallbackHandler(_ => ZIO.never.onInterrupt(cleaned.await))
        fiber   <- keysOf(byUrl).fork
        _       <- TestClock.adjust(5.seconds)
        result  <- fiber.join
        _       <- cleaned.succeed(())
      } yield assertTrue(reasonOf(result).contains("timed out"))
    }.provide(env())
  )

  private val failures = suite("failures")(
    test("after a failed fetch, the WIP is not asked again before minRefreshInterval") {
      for {
        server <- platform()
        _      <- server.answer(500)
        first  <- keysOf(byUrl)
        again  <- keysOf(byUrl)
        n      <- server.requests
        _      <- server.answer(200) *> TestClock.adjust(31.seconds)
        later  <- keysOf(byUrl)
      } yield assertTrue(reasonOf(first).contains("500"), reasonOf(again) == reasonOf(first), n == 1, later.isRight)
    }.provide(env()),
    test("when fetching fails, keys fetched less than maxStale ago are still used") {
      for {
        server <- platform()
        _      <- keysOf(byUrl)
        _      <- server.answer(503)
        _      <- TestClock.adjust(59.minutes)
        kept   <- keysOf(byUrl)
        _      <- TestClock.adjust(2.minutes)
        lost   <- keysOf(byUrl)
        n      <- server.requests
      } yield assertTrue(kept.isRight, reasonOf(lost).contains("503"), n == 3)
    }.provide(env(WipKeyFetchConfig(maxStale = PositiveDuration(1, HOURS))))
  )

  private val acmeContext = Map("registration" -> "acme", "issuer" -> wipIssuer.value)

  /** The lines about keys: zio-http may log too. */
  private def logged = ZTestLogger.logOutput.map(_.filter(_.annotations.contains("registration")))

  private val logging = suite("logging")(
    test("a failed fetch is logged as an error with no keys left, a warning with some, and recovery as info") {
      for {
        server <- platform()
        _      <- server.answer(503)
        _      <- keysOf(byUrl) // fails, nothing to fall back on
        _      <- server.answer(200)
        _      <- keysOf(byUrl) // works again
        _      <- keysOf(byUrl) // works, nothing to log
        _      <- server.answer(503)
        _      <- keysOf(byUrl) // fails, the keys just fetched are used
        lines  <- logged
      } yield assertTrue(
        lines.map(_.logLevel.label) == List(LogLevel.Error, LogLevel.Info, LogLevel.Warning).map(_.label),
        lines.forall(_.annotations == acmeContext),
        lines.head.message().contains("no earlier keys are usable"),
        lines.last.message().contains("still using the keys fetched at")
      )
    }.provide(env(noCache)),
    test("weak keys dropped from a fetched set are logged as a warning") {
      for {
        _     <- platform(JWKSet(List(rsaKey("weak", 1024), wipKey.toPublicJWK).asJava))
        _     <- keysOf(byUrl)
        lines <- logged
      } yield assertTrue(
        lines.map(_.logLevel.label) == List(LogLevel.Warning.label),
        lines.head.message().startsWith("Ignored 1 RSA key(s) under 2048 bits"),
        lines.head.annotations == acmeContext
      )
    }.provide(env())
  )

  def spec: Spec[Any, Any] = suite("WipKeyResolver")(discovery, rotation, limits, failures, logging)
}
