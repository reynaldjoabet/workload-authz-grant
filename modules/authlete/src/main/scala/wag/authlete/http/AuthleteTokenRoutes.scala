package wag.authlete.http

import java.net.URLEncoder
import java.nio.charset.StandardCharsets.{US_ASCII, UTF_8}
import java.security.cert.Certificate
import java.util.Base64
import zio.ZIO
import zio.http.{Method, Request, Response, Routes, handler}

import wag.authlete.token.{TokenRequestHandler, TokenRequestParams}
import wag.model.ByteLimit
import wag.server.http.AuthorizationServerRoutes
import wag.server.token.OAuthError

/** `POST /token`: the token endpoint of an authorization server that runs on Authlete.
  *
  * Serve it over TLS: the token request and response both carry bearer credentials (RFC 6749 section 1.6).
  *
  * A client certificate counts only if this server's own TLS connection received it. One in a request header is
  * ignored, because any caller can send such a header unless a proxy removes it.
  */
object AuthleteTokenRoutes {

  /** @param maxBodyBytes
    *   the largest token request body accepted; a larger one is refused with 413
    */
  def apply(maxBodyBytes: ByteLimit = ByteLimit(64 * 1024)): Routes[TokenRequestHandler, Nothing] =
    Routes(
      Method.POST / "token" -> handler { (request: Request) =>
        val formBody =
          if (ambiguousHeaders(request))
            ZIO.fail(OAuthError.invalidRequest("ambiguous token request headers"))
          else AuthorizationServerRoutes.readForm(request, maxBodyBytes)
        formBody
          .foldZIO(
            error => ZIO.succeed(AuthorizationServerRoutes.error(error)),
            form => ZIO.serviceWithZIO[TokenRequestHandler](_.handle(paramsOf(request, form)))
          ): ZIO[TokenRequestHandler, Nothing, Response]
      }
    )

  // These fields map to single values. Reject duplicates even if a proxy joined them with commas.
  private val credentials = List("Authorization", "DPoP", "OAuth-Client-Attestation", "OAuth-Client-Attestation-PoP")

  private def ambiguousHeaders(request: Request): Boolean =
    credentials.exists { name =>
      val values = request.headers.iterator.filter(_.headerName.equalsIgnoreCase(name))
      values.hasNext && (values.next().renderedValue.contains(",") || values.hasNext)
    }

  private def paramsOf(request: Request, form: Map[String, List[String]]): TokenRequestParams =
    TokenRequestParams(
      parameters = encode(form),
      authorization = request.headers.get("Authorization"),
      clientCertificatePath = request.remoteCertificate.map(pem).toList,
      dpop = request.headers.get("DPoP"),
      clientAttestation = request.headers.get("OAuth-Client-Attestation"),
      clientAttestationPop = request.headers.get("OAuth-Client-Attestation-PoP")
    )

  /** A repeated parameter stays repeated, so that Authlete can refuse it. */
  private def encode(form: Map[String, List[String]]): String =
    form.toList
      .flatMap((name, values) =>
        values.map(value => s"${URLEncoder.encode(name, UTF_8)}=${URLEncoder.encode(value, UTF_8)}")
      )
      .mkString("&")

  private def pem(certificate: Certificate): String = {
    val encoded = Base64.getMimeEncoder(64, "\n".getBytes(US_ASCII)).encodeToString(certificate.getEncoded)
    s"-----BEGIN CERTIFICATE-----\n$encoded\n-----END CERTIFICATE-----\n"
  }
}
