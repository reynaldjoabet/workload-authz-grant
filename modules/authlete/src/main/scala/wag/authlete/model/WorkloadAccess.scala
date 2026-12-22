package wag.authlete.model

import com.authlete.common.dto.IntrospectionResponse

/** What introspection says about an access token that was issued to a workload. JWT access tokens carry the same four
  * as claims.
  *
  * @param workload
  *   The workload to which the access token was issued. This property is available if Workload Authorization Grant
  *   (WAG) was used for access token issuance.
  * @param roles
  *   The roles associated with the access token. This corresponds to the `roles` claim defined in RFC 9068. This
  *   property is available if Workload Authorization Grant (WAG) was used for access token issuance and the WAG
  *   assertion contained a `roles` claim. None if it did not.
  * @param groups
  *   The groups associated with the access token. This corresponds to the `groups` claim defined in RFC 9068. This
  *   property is available if Workload Authorization Grant (WAG) was used for access token issuance and the WAG
  *   assertion contained a `groups` claim. None if it did not.
  * @param entitlements
  *   The entitlements associated with the access token. This corresponds to the `entitlements` claim defined in RFC
  *   9068. This property is available if Workload Authorization Grant (WAG) was used for access token issuance and the
  *   WAG assertion contained a `entitlements` claim. None if it did not.
  */
// Plain strings: a role, group or entitlement is any text the platform chose, with no rule to check.
final case class WorkloadAccess(
    workload: Workload,
    roles: Option[List[String]],
    groups: Option[List[String]],
    entitlements: Option[List[String]]
) derives CanEqual

object WorkloadAccess {

  /** None if the access token was not issued to a workload. */
  def from(response: IntrospectionResponse): Option[Either[String, WorkloadAccess]] =
    Option(response.getWorkload).map { workload =>
      Workload.from(workload).map {
        WorkloadAccess(
          _,
          Option(response.getRoles).map(_.toList),
          Option(response.getGroups).map(_.toList),
          Option(response.getEntitlements).map(_.toList)
        )
      }
    }
}
