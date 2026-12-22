package wag.server.http

import java.net.{InetAddress, UnknownHostException}
import zio.http.DnsResolver
import zio.{Chunk, Trace, ULayer, ZIO, ZLayer}

/** A zio-http name resolver that fails for a host if `addresses` does not allow what it resolves to. Provide it in
  * place of `DnsResolver.default` to the client `WipKeyResolver.http` uses.
  *
  * The client connects to the addresses this returns, so there is no second lookup that could give another answer. It
  * is asked about IP addresses in a URL too.
  */
final class OutgoingAddressResolver(underlying: DnsResolver, addresses: OutgoingAddresses) extends DnsResolver {

  def resolve(host: String)(implicit trace: Trace): ZIO[Any, UnknownHostException, Chunk[InetAddress]] =
    underlying.resolve(host).flatMap { resolved =>
      addresses.refusal(host, resolved) match {
        case Some(reason) => ZIO.fail(UnknownHostException(reason))
        case None         => ZIO.succeed(resolved)
      }
    }
}

object OutgoingAddressResolver {

  /** On zio-http's caching resolver. */
  def layer(addresses: OutgoingAddresses): ULayer[DnsResolver] =
    DnsResolver.default >>> ZLayer.fromFunction(OutgoingAddressResolver(_, addresses))
}
