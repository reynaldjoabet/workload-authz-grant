package wag.server.http

import cats.effect.{IO, Ref}
import com.github.plokhotnyuk.jsoniter_scala.core.writeToString
import fs2.Stream
import munit.CatsEffectSuite
import org.http4s.headers.{`Content-Length`, `Content-Type`}
import org.http4s.{
  HttpVersion,
  MalformedMessageBodyFailure,
  MediaType,
  MediaTypeMismatch,
  MediaTypeMissing,
  Request,
  Status
}

import wag.model.{ByteLimit, HttpsUrl, IssuerId, IssuerMetadata}

class JsoniterEntityCodecSuite extends CatsEffectSuite {
  import JsoniterEntityCodec.given

  private val metadata = IssuerMetadata(IssuerId("https://platform.example"), HttpsUrl("https://platform.example/jwks"))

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

  test("a body over the limit is refused, without reading the rest of it") {
    val small = JsoniterEntityCodec.decoder[IO, IssuerMetadata](ByteLimit(128))
    // Endless, with no Content-Length, one byte at a time: only the first 129 bytes may be read.
    def endless(read: Ref[IO, Int]) = Request[IO]()
      .withBodyStream(Stream.constant[IO, Byte](' '.toByte, chunkSize = 1).evalTap(_ => read.update(_ + 1)))
      .withContentType(`Content-Type`(MediaType.application.json))
    // Says it is too large: the body, which fails when read, is never touched.
    val announced = Request[IO]()
      .withBodyStream(Stream.raiseError[IO](IllegalStateException("read")))
      .withContentType(`Content-Type`(MediaType.application.json))
      .putHeaders(`Content-Length`.unsafeFromLong(10_000))
    for {
      read <- Ref.of[IO, Int](0)
      a    <- endless(read).attemptAs[IssuerMetadata](using small).value
      n    <- read.get
      b    <- announced.attemptAs[IssuerMetadata](using small).value
      c    <- json(writeToString(metadata)).attemptAs[IssuerMetadata](using small).value
    } yield {
      assertEquals(a, Left(JsoniterEntityCodec.BodyTooLarge(128)))
      assertEquals(b, Left(JsoniterEntityCodec.BodyTooLarge(128)))
      assertEquals(a.left.map(_.toHttpResponse[IO](HttpVersion.`HTTP/1.1`).status), Left(Status.PayloadTooLarge))
      assertEquals(c, Right(metadata))
      assertEquals(n, 129)
    }
  }
}
