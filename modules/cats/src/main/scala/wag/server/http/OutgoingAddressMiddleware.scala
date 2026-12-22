package wag.server.http

import cats.effect.{Async, Resource}
import cats.syntax.all.*
import java.net.{InetAddress, UnknownHostException}
import org.http4s.client.Client
import org.http4s.{Request, Uri}

/** An http4s client that looks up each request's host first, and fails the request if `addresses` does not allow what
  * the host resolves to. Wrap the client given to `WipKeyResolver.http` in it.
  *
  * The client then looks the name up again to connect. Both lookups go through the JVM, which keeps an answer for 30
  * seconds (`networkaddress.cache.ttl`), so the connection goes to an address that was checked. '''Do not set that
  * property to 0:''' a DNS server could then give a public address to the check and a private one to the connection.
  */
object OutgoingAddressMiddleware {

  def apply[F[_]: Async](addresses: OutgoingAddresses)(client: Client[F]): Client[F] = addresses match {
    case OutgoingAddresses.Unrestricted => client
    case _ => Client[F](request => Resource.eval(check[F](addresses, request)) *> client.run(request))
  }

  private def check[F[_]: Async](addresses: OutgoingAddresses, request: Request[F]): F[Unit] =
    request.uri.host.traverse_ { host =>
      Async[F].blocking(InetAddress.getAllByName(name(host)).toList).flatMap { resolved =>
        addresses.refusal(host.value, resolved).traverse_(e => UnknownHostException(e).raiseError[F, Unit])
      }
    }

  private def name(host: Uri.Host): String = host match {
    case Uri.Ipv4Address(address) => address.toString
    case Uri.Ipv6Address(address) => address.toString
    case Uri.RegName(name)        => name.toString
  }
}
