package wag.server.token

import zio.test.{Spec, ZIOSpecDefault, assertTrue}
import zio.{IO, Promise, Ref, UIO, ULayer, ZIO, ZLayer}

import wag.model.*
import wag.server.agent.AgentDirectory
import wag.server.policy.{AuthorizationPolicy, GrantedAccess, PermissionRule, PolicyDenial}
import wag.server.registration.{WipKeyResolver, WipRegistration, WipRegistrations}
import wag.server.validation.{ReplayGuard, ValidatedWag, WagError, WagValidator}
import wag.testkit.Fixtures.*
import wag.testkit.ZioFixtures.*

/** The limit on token requests answered at the same time (`maxTokenRequests`). */
object TokenRequestLimitSpec extends ZIOSpecDefault {

  /** An endpoint with one place. `before` runs in each request that has it. */
  private def onePlace(
      before: UIO[Unit],
      keys: ULayer[WipKeyResolver] = WipKeyResolver.static
  ): UIO[TokenEndpoint] = {
    val policy: AuthorizationPolicy = new AuthorizationPolicy {
      def decide(
          wag: ValidatedWag,
          resource: Option[ResourceUri],
          requested: Option[Set[Scope]]
      ): IO[PolicyDenial, GrantedAccess] =
        before *> ZIO.fromEither(PermissionRule.decide(rules, wag, resource, requested))
    }
    ZIO.scoped {
      ZLayer
        .make[TokenEndpoint](
          TokenEndpoint.layer,
          WagValidator.layer,
          ReplayGuard.inMemory,
          AgentDirectory.inMemory,
          keys,
          JwtAccessTokenIssuer.layer(asKey),
          ZLayer.succeed(policy),
          ZLayer.succeed(config.copy(maxTokenRequests = TokenRequestLimit(1))),
          ZLayer.succeed(WipRegistrations.unsafe(acmeRegistration))
        )
        .build
        .map(_.get[TokenEndpoint])
    }
  }

  private val newWag: UIO[Assertion] = issue(wip().issueWag(agentId, asIssuer, claims = roles))

  private def send(endpoint: TokenEndpoint, wag: Assertion) = endpoint.handle(form(wag))

  def spec: Spec[Any, Any] = suite("maxTokenRequests")(
    test("one request over the limit is refused at once, and its WAG can be sent again") {
      for {
        entered  <- Promise.make[Nothing, Unit]
        go       <- Promise.make[Nothing, Unit]
        endpoint <- onePlace(entered.succeed(()) *> go.await)
        first    <- newWag
        second   <- newWag
        running  <- send(endpoint, first).either.fork
        _        <- entered.await
        refused  <- send(endpoint, second).either
        _        <- go.succeed(())
        answered <- running.join
        again    <- send(endpoint, second).either
      } yield failsWith(refused, "temporarily_unavailable", "busy") &&
        assertTrue(
          refused.left.exists(e => e.status == 503 && e.retryAfter.nonEmpty),
          answered.isRight,
          again.isRight
        )
    },
    test("a WAG with a bad signature is refused for that, also when the server is busy") {
      for {
        entered  <- Promise.make[Nothing, Unit]
        endpoint <- onePlace(entered.succeed(()) *> ZIO.never)
        first    <- newWag
        forged   <- issue(wip(key = ecKey(wipKey.getKeyID)).issueWag(agentId, asIssuer, claims = roles))
        running  <- send(endpoint, first).fork
        _        <- entered.await
        refused  <- send(endpoint, forged).either
        _        <- running.interrupt
      } yield failsWith(refused, "invalid_grant", "signature")
    },
    test("a request that waits for keys takes no place") {
      for {
        waiting <- Promise.make[Nothing, Unit]
        calls   <- Ref.make(0)
        // The first request never gets its keys; the others do.
        slow = new WipKeyResolver {
          def keysFor(reg: WipRegistration): IO[WagError.KeysUnavailable, VerificationKeys] =
            calls.updateAndGet(_ + 1).flatMap { call =>
              if (call == 1) waiting.succeed(()) *> ZIO.never else ZIO.succeed(jwks(wipKey))
            }
          def refresh(reg: WipRegistration): IO[WagError.KeysUnavailable, VerificationKeys] = keysFor(reg)
        }
        endpoint <- onePlace(ZIO.unit, ZLayer.succeed(slow))
        first    <- newWag
        second   <- newWag
        stuck    <- send(endpoint, first).fork
        _        <- waiting.await
        answered <- send(endpoint, second).either
        _        <- stuck.interrupt
      } yield assertTrue(answered.isRight)
    },
    test("a request that fails, crashes or is interrupted gives its place back") {
      for {
        entered  <- Promise.make[Nothing, Unit]
        calls    <- Ref.make(0)
        endpoint <- onePlace(calls.updateAndGet(_ + 1).flatMap {
          case 1 => ZIO.dieMessage("crash")
          case 2 => entered.succeed(()) *> ZIO.never
          case _ => ZIO.unit
        })
        wag         <- newWag
        crashed     <- send(endpoint, wag).exit
        replayed    <- send(endpoint, wag).either // its jti was used up before the crash
        interrupted <- newWag.flatMap(send(endpoint, _)).fork
        _           <- entered.await
        _           <- interrupted.interrupt
        after       <- newWag.flatMap(send(endpoint, _)).either
      } yield failsWith(replayed, "invalid_grant", "already used") &&
        assertTrue(crashed.causeOption.exists(_.isDie), after.isRight)
    }
  )
}
