package wag.server.http

import java.net.InetAddress
import munit.FunSuite

import wag.server.http.OutgoingAddresses.*

class OutgoingAddressesSuite extends FunSuite {

  private def allowed(rule: OutgoingAddresses, addresses: String*): Boolean =
    rule.refusal("host.example", addresses.map(InetAddress.getByName(_))).isEmpty

  private def check(rule: OutgoingAddresses, expected: Boolean)(addresses: String*): Unit =
    addresses.foreach(a => assertEquals(allowed(rule, a), expected, s"$rule $a"))

  private val public = List(
    "8.8.8.8",
    "9.255.255.255",
    "11.0.0.0",
    "100.63.255.255",
    "100.128.0.0",
    "172.15.255.255",
    "172.32.0.0",
    "198.17.255.255",
    "198.20.0.0",
    "223.255.255.255",
    "2606:4700:4700::1111",
    "2001:4860:4860::8888",
    "64:ff9b::808:808", // 8.8.8.8 through NAT64
    "2002:808:808::1"   // 8.8.8.8 through 6to4
  )

  private val privateNetworks = List(
    "10.0.0.1",
    "172.16.0.1",
    "172.31.255.255",
    "192.168.1.1",
    "fd12:3456::1",
    "64:ff9b::a00:1",
    "::ffff:10.0.0.1"
  )

  private val reserved = List(
    "0.0.0.0",
    "100.100.100.200",
    "127.0.0.1",
    "127.1.2.3",
    "168.63.129.16",
    "169.254.169.254",
    "192.0.0.1",
    "192.0.2.1",
    "198.18.0.1",
    "198.19.255.255",
    "198.51.100.1",
    "203.0.113.1",
    "224.0.0.1",
    "255.255.255.255",
    "::",
    "::1",
    "::ffff:127.0.0.1",
    "::7f00:1",
    "64:ff9b::7f00:1",
    "64:ff9b::a9fe:a9fe",
    "2002:7f00:1::1",
    "2001::1",
    "2001:db8::1",
    "3fff::1",
    "fd00:ec2::254",
    "fe80::1",
    "fec0::1",
    "ff02::1"
  )

  test("public addresses may be called") {
    check(PublicOnly, expected = true)(public*)
    check(PrivateNetworksAllowed, expected = true)(public*)
  }

  test("private networks only when they are allowed") {
    check(PublicOnly, expected = false)(privateNetworks*)
    check(PrivateNetworksAllowed, expected = true)(privateNetworks*)
  }

  test("loopback, link-local, metadata and reserved addresses never") {
    check(PublicOnly, expected = false)(reserved*)
    check(PrivateNetworksAllowed, expected = false)(reserved*)
    check(Unrestricted, expected = true)(reserved*)
  }

  test("one refused address among several refuses the host") {
    assert(!allowed(PublicOnly, "8.8.8.8", "127.0.0.1"))
    assert(!allowed(PrivateNetworksAllowed, "10.0.0.1", "169.254.169.254"))
  }

  test("no resolved addresses at all is refused unless unrestricted") {
    assert(PublicOnly.refusal("empty.example", Nil).isDefined)
    assert(PrivateNetworksAllowed.refusal("empty.example", Nil).isDefined)
    assert(Unrestricted.refusal("empty.example", Nil).isEmpty)
  }

  test("the message names the host, not the address") {
    val message = PublicOnly.refusal("keys.example", List(InetAddress.getByName("10.1.2.3"))).getOrElse("")
    assert(message.startsWith("keys.example ") && !message.contains("10.1.2.3"), message)
  }
}
