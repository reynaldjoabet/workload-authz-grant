package wag.server.http

import cats.effect.IO
import munit.CatsEffectSuite
import org.http4s.headers.`Content-Type`
import org.http4s.{MalformedMessageBodyFailure, MediaType, MediaTypeMismatch, MediaTypeMissing, Request}

import wag.model.IssuerMetadata

class JsoniterEntityCodecSuite extends CatsEffectSuite {
  import JsoniterEntityCodec.given

  private val metadata = IssuerMetadata("https://platform.example", "https://platform.example/jwks")

  private def json(body: String) =
    Request[IO]().withEntity(body).withContentType(`Content-Type`(MediaType.application.json))

  test("a body it writes is application/json and reads back") {
    val req = Request[IO]().withEntity(metadata)
    assertEquals(req.contentType, Some(`Content-Type`(MediaType.application.json)))
    req.as[IssuerMetadata].assertEquals(metadata)
  }

  test("invalid JSON is malformed, and the error does not contain the body") {
    json("""{"issuer":"secret""").attemptAs[IssuerMetadata].value.map {
      case Left(e: MalformedMessageBodyFailure) =>
        val cause = e.cause.map(_.getMessage).getOrElse("")
        assert(cause.nonEmpty && !cause.contains("secret"), cause)
      case other => fail(s"expected a malformed body, got $other")
    }
  }

  test("JSON missing a field is malformed") {
    json("""{"issuer":"https://platform.example"}""").attemptAs[IssuerMetadata].value.map { r =>
      assert(r.left.exists(_.isInstanceOf[MalformedMessageBodyFailure]), r)
    }
  }

  test("a body that is not application/json, or has no content type, is refused") {
    for {
      text <- Request[IO]().withEntity("{}").attemptAs[IssuerMetadata].value
      none <- Request[IO]().withEntity("{}").removeHeader[`Content-Type`].attemptAs[IssuerMetadata].value
    } yield {
      assert(text.left.exists(_.isInstanceOf[MediaTypeMismatch]), text.toString)
      assert(none.left.exists(_.isInstanceOf[MediaTypeMissing]), none.toString)
    }
  }
}
