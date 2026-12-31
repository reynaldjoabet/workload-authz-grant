package wag.server.http

import java.net.InetAddress

/** Which addresses the key fetches may connect to.
  *
  * The Workload Identity Provider chooses the `jwks_uri` in its metadata. Without a check, a hostile or broken document
  * could make this server send requests to itself, to services inside its network, or to the cloud's metadata service
  * (server-side request forgery).
  *
  * The check is on the address a host name resolves to, not on the name: anyone can publish a DNS name that points to
  * `127.0.0.1`.
  */
enum OutgoingAddresses derives CanEqual {

  /** Public internet addresses only. */
  case PublicOnly

  /** Also the private networks `10.0.0.0/8`, `172.16.0.0/12`, `192.168.0.0/16` and `fc00::/7`, for parties reached over
    * an internal network. Never loopback, link-local or metadata addresses.
    */
  case PrivateNetworksAllowed

  /** No check, for tests against a server on the same machine. */
  case Unrestricted

  /** Why `host`, which resolves to `addresses`, may not be called; None if it may. One refused address is enough: which
    * of them a connection would use is not known here. No address at all is refused too, so that a resolver that
    * returns nothing never counts as a pass.
    */
  def refusal(host: String, addresses: Iterable[InetAddress]): Option[String] = {
    val kinds = addresses.map(AddressKind.of).toSet
    this match {
      case Unrestricted                              => None
      case _ if kinds.isEmpty                        => Some(s"$host resolves to no address")
      case _ if kinds.contains(AddressKind.Reserved) =>
        Some(s"$host resolves to a loopback, link-local or reserved address, which is never called")
      case PublicOnly if kinds.contains(AddressKind.Private) =>
        Some(s"$host resolves to an address in a private network, which is not allowed")
      case _ => None
    }
  }
}

/** What an IP address is for, from the IANA special-purpose address registries (RFC 6890). */
private[wag] enum AddressKind derives CanEqual {
  case Public, Private

  /** Loopback, link-local, multicast, documentation, metadata services and everything else that no other party has. */
  case Reserved
}

private[wag] object AddressKind {

  def of(address: InetAddress): AddressKind = ofBytes(address.getAddress.toVector.map(_ & 0xff))

  private def ofBytes(bytes: Vector[Int]): AddressKind = {
    def in(ranges: List[Range]): Boolean = ranges.exists(_.contains(bytes))

    if (bytes.length == 4) {
      if (in(PrivateV4)) Private else if (in(ReservedV4)) Reserved else Public
    } else if (in(MetadataV6)) Reserved
    else if (in(PrivateV6)) Private
    // Addresses that carry an IPv4 address are what that address is.
    else if (in(MappedV4)) ofBytes(bytes.takeRight(4))
    else if (in(SixToFour)) ofBytes(bytes.slice(2, 6))
    else if (in(GlobalV6) && !in(ReservedV6)) Public
    else Reserved
  }

  /** The addresses whose first `bits` bits are those of `prefix`. */
  private final case class Range(prefix: Vector[Int], bits: Int) {
    def contains(address: Vector[Int]): Boolean =
      address.length == prefix.length && address.zip(prefix).zipWithIndex.forall { case ((a, p), i) =>
        val shift = 8 - math.min(8, math.max(0, bits - i * 8))
        (a >> shift) == (p >> shift)
      }
  }

  /** `10.0.0.0/8` */
  private def range(cidr: String): Range = {
    val (address, bits) = cidr.splitAt(cidr.indexOf('/'))
    // getByName looks nothing up for a literal address. InetAddress.ofLiteral needs Java 22, and this runs on 21 too.
    Range(InetAddress.getByName(address).getAddress.toVector.map(_ & 0xff), bits.drop(1).toInt)
  }

  private val PrivateV4 = List("10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16").map(range)

  private val ReservedV4 = List(
    "0.0.0.0/8",        // this host
    "100.64.0.0/10",    // shared by carriers; also Alibaba Cloud's metadata service
    "127.0.0.0/8",      // loopback
    "168.63.129.16/32", // Azure's platform service, in a public range
    "169.254.0.0/16",   // link-local; the metadata service of most clouds
    "192.0.0.0/24",     // protocol assignments
    "192.0.2.0/24",     // documentation
    "192.88.99.0/24",   // 6to4 relays, no longer used
    "198.18.0.0/15",    // benchmarks
    "198.51.100.0/24",  // documentation
    "203.0.113.0/24",   // documentation
    "224.0.0.0/3"       // multicast, future use and broadcast
  ).map(range)

  private val PrivateV6 = List("fc00::/7").map(range)

  /** AWS's metadata service and its neighbours, inside the private range. */
  private val MetadataV6 = List("fd00:ec2::/32").map(range)

  /** NAT64, which IPv6-only networks reach IPv4 hosts through. Java itself reads `::ffff:0:0/96` as IPv4. */
  private val MappedV4 = List("64:ff9b::/96").map(range)

  private val SixToFour = List("2002::/16").map(range)

  /** The only range global unicast addresses are given out from. */
  private val GlobalV6 = List("2000::/3").map(range)

  private val ReservedV6 = List(
    "2001::/23",     // protocol assignments, Teredo among them
    "2001:db8::/32", // documentation
    "3fff::/20"      // documentation
  ).map(range)
}
