package wag.authlete.model

import com.authlete.common.dto.Service

/** The Workload Authorization Grant (WAG) settings of an Authlete service.
  *
  * Authlete stores them: they are read and changed with `getService` and `updateService` of
  * [[wag.authlete.AuthleteClient]]. This server's own settings are in [[wag.authlete.AuthleteConfig]].
  *
  * @param supported
  *   The flag indicating whether Workload Authorization Grant (WAG) is supported: `wagSupported`.
  * @param workloadIdentityProviders
  *   Trusted Workload Identity Providers. This service accepts Workload Authorization Grant (WAG) JWTs issued by the
  *   providers.
  * @param resourceOptional
  *   The flag indicating whether the `resource` request parameter is optional in workload authorization grant requests:
  *   `wagResourceOptional`.
  */
final case class WagServiceConfig(
    supported: Boolean,
    workloadIdentityProviders: List[WorkloadIdentityProvider],
    resourceOptional: Boolean = false
) derives CanEqual {

  /** Sets them on `service`, and leaves its other settings as they are. It changes and returns the same object. */
  def applyTo(service: Service): Service =
    service
      .setWagSupported(supported)
      .setWorkloadIdentityProviders(workloadIdentityProviders.map(_.toJava).toArray)
      .setWagResourceOptional(resourceOptional)
}

object WagServiceConfig {

  /** Fails with the first provider that is not valid. */
  def from(service: Service): Either[String, WagServiceConfig] =
    Option(service.getWorkloadIdentityProviders).fold(Nil)(_.toList).partitionMap(WorkloadIdentityProvider.from) match {
      case (Nil, providers) => Right(WagServiceConfig(service.isWagSupported, providers, service.isWagResourceOptional))
      case (invalid :: _, _) => Left(invalid)
    }
}
