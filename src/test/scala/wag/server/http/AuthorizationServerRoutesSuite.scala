package wag.server.http

import cats.effect.IO
import io.circe.Json
import munit.CatsEffectSuite
import org.http4s.circe.*
import org.http4s.implicits.*
import org.http4s.{Method, Request, UrlForm}
import org.typelevel.ci.CIString

import wag.Wag
import wag.model.*
import wag.provider.*
import wag.server.*
import wag.server.agent.*
import wag.server.http.*
import wag.server.metadata.AuthorizationServerMetadata
import wag.server.policy.*
import wag.server.registration.*
import wag.server.token.*
import wag.server.validation.*
import wag.testkit.Fixtures.*
class AuthorizationServerRoutesSuite extends CatsEffectSuite {

  private def app =
    endpoint().map(ep => AuthorizationServerRoutes[IO](ep, AuthorizationServerMetadata.json(config)).orNotFound)

  private def post(form: UrlForm) = Request[IO](Method.POST, uri"/token").withEntity(form)

  test("POST /token returns a bearer token, no refresh token, and no-store") {
    for {
      routes    <- app
      assertion <- wip().issueWag(agentId, asIssuer, claims = roles)
      resp <- routes.run(post(UrlForm("grant_type" -> Wag.GrantType, "assertion" -> assertion, "resource" -> apiUrl)))
      body <- resp.as[Json]
    } yield {
      assertEquals(resp.status.code, 200)
      assertEquals(resp.headers.get(CIString("Cache-Control")).map(_.head.value), Some("no-store"))
      val c = body.hcursor
      assertEquals(c.get[String]("token_type"), Right("Bearer"))
      assert(c.get[String]("access_token").isRight)
      assertEquals(c.get[String]("scope"), Right("comments:write tickets:read"))
      assert(c.downField("refresh_token").failed)
    }
  }

  test("errors are OAuth JSON with status 400") {
    for {
      routes <- app
      resp   <- routes.run(post(UrlForm("grant_type" -> Wag.GrantType, "assertion" -> "junk")))
      body   <- resp.as[Json]
    } yield {
      assertEquals(resp.status.code, 400)
      assertEquals(body.hcursor.get[String]("error"), Right("invalid_grant"))
      assert(body.hcursor.get[String]("error_description").isRight)
    }
  }

  test("a body that is not form-encoded is invalid_request") {
    for {
      routes <- app
      resp   <- routes.run(Request[IO](Method.POST, uri"/token").withEntity(Json.obj()))
      body   <- resp.as[Json]
    } yield assertEquals(body.hcursor.get[String]("error"), Right("invalid_request"))
  }

  test("metadata advertises the WAG grant profile and jwt-bearer (section 8)") {
    for {
      routes <- app
      resp   <- routes.run(Request[IO](Method.GET, uri"/.well-known/oauth-authorization-server"))
      body   <- resp.as[Json]
    } yield {
      val c = body.hcursor
      assertEquals(c.get[String]("issuer"), Right(asIssuer.value))
      assertEquals(c.get[List[String]]("grant_types_supported"), Right(List(Wag.GrantType)))
      assertEquals(c.get[List[String]]("authorization_grant_profiles_supported"), Right(List(Wag.GrantProfile)))
    }
  }
}
