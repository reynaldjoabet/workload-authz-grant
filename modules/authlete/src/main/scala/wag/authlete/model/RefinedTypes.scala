package wag.authlete.model

import io.github.iltotore.iron.*
import io.github.iltotore.iron.constraint.all.*

/** The number of a service on an Authlete server. It is part of the path of every API call. */
type ServiceId = ServiceId.T
object ServiceId extends RefinedSubtype[Long, Positive] {
  given CanEqual[T, T] = CanEqual.derived
}

/** The value of the claim named by [[WorkloadIdentityProvider.tenantClaimName]]. */
type TenantId = TenantId.T
object TenantId extends RefinedSubtype[String, Not[Blank]] {
  given CanEqual[T, T] = CanEqual.derived
}

/** The unique identifier of an end-user, as the authorization server knows them. */
type Subject = Subject.T
object Subject extends RefinedSubtype[String, Not[Blank]] {
  given CanEqual[T, T] = CanEqual.derived
}
