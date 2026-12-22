package wag.zio.server.http

import java.nio.charset.StandardCharsets.UTF_8
import zio.test.{Spec, ZIOSpecDefault, assertTrue}

object FormBodySpec extends ZIOSpecDefault {

  private def decode(body: String) = FormBody.decode(body, UTF_8)

  def spec: Spec[Any, Any] = suite("FormBody")(
    test("names and values are decoded, and + is a space") {
      assertTrue(decode("a%20b=c%26d&scope=x+y") == Some(Map("a b" -> List("c&d"), "scope" -> List("x y"))))
    },
    test("every value of a repeated parameter is kept, in order") {
      assertTrue(decode("a=1&b=2&a=3") == Some(Map("a" -> List("1", "3"), "b" -> List("2"))))
    },
    test("only & separates parameters, and only the first = ends the name") {
      assertTrue(decode("a=1;b=2&c=d=e") == Some(Map("a" -> List("1;b=2"), "c" -> List("d=e"))))
    },
    test("an empty body, empty pairs and names without a value are allowed") {
      assertTrue(decode("") == Some(Map.empty), decode("&&a&b=&") == Some(Map("a" -> List(""), "b" -> List(""))))
    },
    test("a broken percent escape is refused") {
      assertTrue(decode("a=%zz").isEmpty, decode("a=%2").isEmpty)
    }
  )
}
