package wag.server.token

import cats.effect.{Deferred, IO, Ref}
import cats.syntax.all.*
import munit.CatsEffectSuite

import wag.model.*
import wag.server.policy.{AuthorizationPolicy, GrantedAccess, PermissionRule, PolicyDenial}
import wag.server.registration.{WipKeyResolver, WipRegistration, WipRegistrations}
import wag.server.validation.ValidatedWag
import wag.testkit.CatsFixtures.*
import wag.testkit.Fixtures.*

/** The limit on token requests answered at the same time (`maxTokenRequests`). */
class TokenRequestLimitSuite extends CatsEffectSuite {

  /** An endpoint with one place. `before` runs in each request that has it. */
  private def onePlace(
      before: IO[Unit],
      keys: WipKeyResolver[IO] = WipKeyResolver.static[IO]
  ): IO[TokenEndpoint[IO]] = {
    val policy = new AuthorizationPolicy[IO] {
      def decide(
          wag: ValidatedWag,
          resource: Option[ResourceUri],
          requested: Option[Set[Scope]]
      ): IO[Either[PolicyDenial, GrantedAccess]] =
        before.as(PermissionRule.decide(rules, wag, resource, requested))
    }
    val limited = config.copy(maxTokenRequests = TokenRequestLimit(1))
    TokenEndpoint.inMemory[IO](
      limited,
      WipRegistrations.unsafe(acmeRegistration),
      keys,
      policy,
      JwtAccessTokenIssuer[IO](limited, asKey)
    )
  }

  private val newWag: IO[Assertion] = wip().issueWag(agentId, asIssuer, claims = roles)

  test("one request over the limit is refused at once, and its WAG can be sent again") {
    for {
      entered  <- Deferred[IO, Unit]
      go       <- Deferred[IO, Unit]
      endpoint <- onePlace(entered.complete(()) *> go.get)
      first    <- newWag
      second   <- newWag
      running  <- endpoint.handle(form(first)).start
      _        <- entered.get
      refused  <- endpoint.handle(form(second))
      _        <- go.complete(())
      answered <- running.joinWithNever
      again    <- endpoint.handle(form(second))
    } yield {
      val error = errorOf(refused, "temporarily_unavailable")
      assertEquals(error.status, 503)
      assert(error.retryAfter.nonEmpty)
      expectToken(answered)
      expectToken(again)
    }
  }

  test("a WAG with a bad signature is refused for that, also when the server is busy") {
    for {
      entered  <- Deferred[IO, Unit]
      endpoint <- onePlace(entered.complete(()) *> IO.never)
      first    <- newWag
      forged   <- wip(key = ecKey(wipKey.getKeyID)).issueWag(agentId, asIssuer, claims = roles)
      running  <- endpoint.handle(form(first)).start
      _        <- entered.get
      refused  <- endpoint.handle(form(forged))
      _        <- running.cancel
    } yield expectError(refused, "invalid_grant")
  }

  test("a request that waits for keys takes no place") {
    for {
      waiting <- Deferred[IO, Unit]
      calls   <- Ref[IO].of(0)
      // The first request never gets its keys; the others do.
      slow = new WipKeyResolver[IO] {
        def keysFor(reg: WipRegistration): IO[Either[String, VerificationKeys]] =
          calls.updateAndGet(_ + 1).flatMap { call =>
            if (call == 1) waiting.complete(()) *> IO.never
            else IO.pure(jwks(wipKey).asRight[String])
          }
        def refresh(reg: WipRegistration): IO[Either[String, VerificationKeys]] = keysFor(reg)
      }
      endpoint <- onePlace(IO.unit, slow)
      first    <- newWag
      second   <- newWag
      stuck    <- endpoint.handle(form(first)).start
      _        <- waiting.get
      answered <- endpoint.handle(form(second))
      _        <- stuck.cancel
    } yield expectToken(answered)
  }

  test("a request that fails, crashes or is canceled gives its place back") {
    for {
      entered  <- Deferred[IO, Unit]
      calls    <- Ref[IO].of(0)
      endpoint <- onePlace(calls.updateAndGet(_ + 1).flatMap {
        case 1 => IO.raiseError(RuntimeException("crash"))
        case 2 => entered.complete(()) *> IO.never
        case _ => IO.unit
      })
      wag      <- newWag
      crashed  <- endpoint.handle(form(wag)).attempt
      replayed <- endpoint.handle(form(wag)) // its jti was used up before the crash
      canceled <- newWag.flatMap(w => endpoint.handle(form(w))).start
      _        <- entered.get
      _        <- canceled.cancel
      after    <- newWag.flatMap(w => endpoint.handle(form(w)))
    } yield {
      assert(crashed.isLeft)
      expectError(replayed, "invalid_grant")
      expectToken(after)
    }
  }
}
