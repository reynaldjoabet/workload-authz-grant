package wag.server.http

import java.util.UUID
import munit.FunSuite

class RequestIdSuite extends FunSuite {

  test("a caller's id is kept if it is safe to log") {
    assertEquals(RequestId.fromHeader(Some("web-1.a_B")).map(id => id: String), Some("web-1.a_B"))
    assert(RequestId.fromHeader(Some("a" * 128)).isDefined)
  }

  test("an id that is missing, too long or could forge a log line is not used") {
    val refused = List("", "a" * 129, "a b", "a\nERROR forged", "a\r\n", "a=b", "é")
    refused.foreach(value => assertEquals(RequestId.fromHeader(Some(value)), None, value))
    assertEquals(RequestId.fromHeader(None), None)
  }

  test("a generated id meets the rule") {
    assert(RequestId.either(RequestId.fromUuid(UUID.randomUUID())).isRight)
  }
}
