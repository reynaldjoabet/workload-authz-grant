package wag.authlete

import io.github.iltotore.iron.*
import scala.concurrent.duration.SECONDS
import zio.{Chunk, Config, Layer, ZIO, ZLayer}

import wag.authlete.model.ServiceId
import wag.model.{ByteLimit, HttpsUrl, PositiveDuration}

/** Which Authlete server to call, and as which service.
  *
  * @param baseUrl
  *   the Authlete server, e.g. `https://us.authlete.com`
  * @param accessToken
  *   an access token for the service, sent as a bearer token
  * @param timeout
  *   for one API call, connecting included
  * @param maxBodyBytes
  *   the largest API response accepted
  */
final case class AuthleteConfig(
    baseUrl: HttpsUrl,
    serviceId: ServiceId,
    accessToken: Config.Secret,
    timeout: PositiveDuration = PositiveDuration(10, SECONDS),
    maxBodyBytes: ByteLimit = ByteLimit(1024 * 1024)
)

object AuthleteConfig {

  /** `authlete.base-url`, `authlete.service-id` and `authlete.access-token`. None has a default. */
  val config: Config[AuthleteConfig] = {
    val baseUrl   = Config.string("base-url").mapOrFail(HttpsUrl.either(_).left.map(invalid("base-url", _)))
    val serviceId = Config.long("service-id").mapOrFail(ServiceId.either(_).left.map(invalid("service-id", _)))
    (baseUrl ++ serviceId ++ Config.secret("access-token"))
      .map((baseUrl, serviceId, accessToken) => AuthleteConfig(baseUrl, serviceId, accessToken))
      .nested("authlete")
  }

  val layer: Layer[Config.Error, AuthleteConfig] = ZLayer.fromZIO(ZIO.config(config))

  /** Names the setting, which `mapOrFail` leaves out. */
  private def invalid(setting: String, message: String): Config.Error =
    Config.Error.InvalidData(Chunk(setting), message)
}
