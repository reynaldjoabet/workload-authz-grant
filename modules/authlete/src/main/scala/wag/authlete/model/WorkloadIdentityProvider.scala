package wag.authlete.model

import com.authlete.common.dto.WorkloadIdentityProvider as JWorkloadIdentityProvider

import wag.model.{ClaimName, IssuerId}

/** Workload Identity Provider.
  *
  * This class holds the information required for Workload Identity Provider registration.
  *
  * Because the current Authlete implementation does not support direct JWK Set registration, this class does not
  * include properties for that purpose. Instead, Workload Identity Providers must include a `jwks_uri` parameter in
  * their metadata and publish their JWK Set documents at the location indicated by that parameter.
  *
  * @param identifier
  *   The issuer identifier of the Workload Identity Provider. This property is mandatory, and its value must be an
  *   HTTP-accessible URL with no query or fragment component. (`IssuerId` also requires `https`.)
  * @param tenantClaimName
  *   The name of the claim used to distinguish Workload Identity Providers when they share the same issuer identifier,
  *   for example `tenant`. This property is optional.
  *
  * In cases where each Workload Identity Provider has its own issuer identifier, the identifier alone is sufficient to
  * identify the provider. However, when multiple Workload Identity Providers share the same issuer identifier, an
  * additional distinguishing attribute is required. Workload Authorization Grant (WAG) assertions issued by such
  * providers are expected to contain a claim that differentiates them. This property specifies the name of that claim.
  *
  * If a non-empty value is set for this property, WAG assertions issued by the Workload Identity Provider must contain
  * the specified claim.
  */
final case class WorkloadIdentityProvider(identifier: IssuerId, tenantClaimName: Option[ClaimName] = None)
    derives CanEqual {

  def toJava: JWorkloadIdentityProvider = {
    val provider = JWorkloadIdentityProvider().setIdentifier(identifier)
    tenantClaimName.fold(provider)(provider.setTenantClaimName(_))
  }
}

object WorkloadIdentityProvider {

  /** Authlete's own type, checked. An empty claim name counts as none, as it does for Authlete. */
  def from(provider: JWorkloadIdentityProvider): Either[String, WorkloadIdentityProvider] =
    IssuerId
      .either(Option(provider.getIdentifier).getOrElse(""))
      .left
      .map(e => s"workloadIdentityProviders.identifier: $e")
      .map(WorkloadIdentityProvider(_, Option(provider.getTenantClaimName).flatMap(ClaimName.option)))
}
