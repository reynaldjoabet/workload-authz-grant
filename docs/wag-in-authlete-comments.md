# Authlete's comments on WAG, word for word

Every comment about WAG in the Java sources of [authlete-java-common][source], with the declaration it
describes. Method bodies are left out. For an explanation, read
[wag-in-authlete.md](wag-in-authlete.md) instead.

Copyright (C) Authlete, Inc., licensed under the [Apache License, Version 2.0][license]. The text is
unchanged; only the indentation was reduced.

[source]: https://github.com/authlete/authlete-java-common
[license]: https://www.apache.org/licenses/LICENSE-2.0

## WorkloadIdentityProvider.java

`com.authlete.common.dto.WorkloadIdentityProvider`

```java
/**
 * Workload Identity Provider.
 *
 * <p>
 * This class holds the information required for Workload Identity Provider
 * registration.
 * </p>
 *
 * <p>
 * The {@code identifier} property represents the issuer identifier of the
 * Workload Identity Provider. This property is mandatory, and its value
 * must be an HTTP-accessible URL with no query or fragment component.
 * </p>
 *
 * <p>
 * The {@code tenantClaimName} property represents the name of the claim
 * used to distinguish Workload Identity Providers when they share the same
 * issuer identifier. This property is optional.
 * </p>
 *
 * <p>
 * Because the current Authlete implementation does not support direct JWK
 * Set registration, this class does not include properties for that purpose.
 * Instead, Workload Identity Providers must include a {@code jwks_uri}
 * parameter in their metadata and publish their JWK Set documents at the
 * location indicated by that parameter.
 * </p>
 *
 * @since 4.54
 * @since Authlete 3.0.41
 */
public class WorkloadIdentityProvider implements Serializable
```

```java
/**
 * The issuer identifier of this Workload Identity Provider.
 */
private String identifier;
```

```java
/**
 * The name of the claim used to distinguish Workload Identity Providers
 * when they share the same identifier.
 */
private String tenantClaimName;
```

```java
/**
 * Get the issuer identifier of this Workload Identity Provider.
 *
 * @return
 *         The issuer identifier.
 */
public String getIdentifier()
```

```java
/**
 * Set the issuer identifier of this Workload Identity Provider.
 *
 * @param identifier
 *         The issuer identifier. It must be an HTTP-accessible URL with
 *         no query or fragment component.
 *
 * @return
 *         {@code this} object.
 */
public WorkloadIdentityProvider setIdentifier(String identifier)
```

```java
/**
 * Get the name of the claim used to distinguish Workload Identity
 * Providers when they share the same issuer identifier.
 *
 * <p>
 * In cases where each Workload Identity Provider has its own issuer
 * identifier, the identifier alone is sufficient to identify the provider.
 * However, when multiple Workload Identity Providers share the same issuer
 * identifier, an additional distinguishing attribute is required. Workload
 * Authorization Grant (WAG) assertions issued by such providers are expected
 * to contain a claim that differentiates them. This {@code tenantClaimName}
 * property specifies the name of that claim.
 * </p>
 *
 * <p>
 * If a non-empty value is set for this property, WAG assertions issued by
 * the Workload Identity Provider must contain the specified claim.
 * </p>
 *
 * @return
 *         The name of the claim for multi-tenancy. For example,
 *         {@code "tenant"}.
 */
public String getTenantClaimName()
```

```java
/**
 * Set the name of the claim used to distinguish Workload Identity
 * Providers when they share the same issuer identifier.
 *
 * <p>
 * In cases where each Workload Identity Provider has its own issuer
 * identifier, the identifier alone is sufficient to identify the provider.
 * However, when multiple Workload Identity Providers share the same issuer
 * identifier, an additional distinguishing attribute is required. Workload
 * Authorization Grant (WAG) assertions issued by such providers are expected
 * to contain a claim that differentiates them. This {@code tenantClaimName}
 * property specifies the name of that claim.
 * </p>
 *
 * <p>
 * If a non-empty value is set for this property, WAG assertions issued by
 * the Workload Identity Provider must contain the specified claim.
 * </p>
 *
 * @param tenantClaimName
 *         The name of the claim for multi-tenancy. For example,
 *         {@code "tenant"}.
 *
 * @return
 *         {@code this} object.
 */
public WorkloadIdentityProvider setTenantClaimName(String tenantClaimName)
```


## Workload.java

`com.authlete.common.dto.Workload`

```java
/**
 * Workload information.
 *
 * <p>
 * This class represents information about the workload associated with an
 * access token issued by Workload Authorization Grant (WAG).
 * </p>
 *
 * @since 4.54
 * @since Authlete 3.0.41
 */
public class Workload implements Serializable
```

```java
/**
 * The issuer identifier of the Workload Identity Provider.
 */
private String provider;
```

```java
/**
 * The tenant identifier.
 */
private String tenant;
```

```java
/**
 * The workload identifier.
 */
private String identifier;
```

```java
/**
 * The nickname of the workload.
 */
private String nickname;
```

```java
/**
 * Get the issuer identifier of the Workload Identity Provider.
 *
 * <p>
 * This corresponds to the {@code iss} claim in the Workload Authorization
 * Grant (WAG) assertion.
 * </p>
 *
 * @return
 *         The issuer identifier of the Workload Identity Provider.
 */
public String getProvider()
```

```java
/**
 * Set the issuer identifier of the Workload Identity Provider.
 *
 * <p>
 * This corresponds to the {@code iss} claim in the Workload Authorization
 * Grant (WAG) assertion.
 * </p>
 *
 * @param provider
 *         The issuer identifier of the Workload Identity Provider.
 *
 * @return
 *         {@code this} object.
 */
public Workload setProvider(String provider)
```

```java
/**
 * Get the tenant identifier.
 *
 * <p>
 * If the Workload Identity Provider registration specifies a claim name
 * to distinguish providers sharing the same issuer identifier, the claim
 * must be included in the Workload Authorization Grant (WAG) assertion.
 * This property corresponds to the claim.
 * </p>
 *
 * @return
 *         The tenant identifier.
 */
public String getTenant()
```

```java
/**
 * Set the tenant identifier.
 *
 * <p>
 * If the Workload Identity Provider registration specifies a claim name
 * to distinguish providers sharing the same issuer identifier, the claim
 * must be included in the Workload Authorization Grant (WAG) assertion.
 * This property corresponds to the claim.
 * </p>
 *
 * @param tenant
 *         The tenant identifier.
 *
 * @return
 *         {@code this} object.
 */
public Workload setTenant(String tenant)
```

```java
/**
 * Get the workload identifier (also known as the agent identifier in the
 * context of Workload Authorization Grant).
 *
 * <p>
 * This corresponds to the {@code sub} claim in the Workload Authorization
 * Grant (WAG) assertion.
 * </p>
 *
 * @return
 *         The workload identifier.
 */
public String getIdentifier()
```

```java
/**
 * Set the workload identifier (also known as the agent identifier in the
 * context of Workload Authorization Grant).
 *
 * <p>
 * This corresponds to the {@code sub} claim in the Workload Authorization
 * Grant (WAG) assertion.
 * </p>
 *
 * @param identifier
 *         The workload identifier.
 *
 * @return
 *         {@code this} object.
 */
public Workload setIdentifier(String identifier)
```

```java
/**
 * Get the human-readable nickname of the workload.
 *
 * <p>
 * This corresponds to the {@code nickname} claim in the Workload Authorization
 * Grant (WAG) assertion.
 * </p>
 *
 * @return
 *         The nickname of the workload.
 */
public String getNickname()
```

```java
/**
 * Set the human-readable nickname of the workload.
 *
 * <p>
 * This corresponds to the {@code nickname} claim in the Workload Authorization
 * Grant (WAG) assertion.
 * </p>
 *
 * @param nickname
 *         The nickname of the workload.
 *
 * @return
 *         {@code this} object.
 */
public Workload setNickname(String nickname)
```


## Service.java

`com.authlete.common.dto.Service`

From the class comment:

```java
 *   <tr>
 *     <td>{@code workload}</td>
 *     <td>object</td>
 *     <td>
 *       <p>
 *       Information about the workload to which the access token was issued.
 *       This property is available if Workload Authorization Grant (a profile
 *       of JWT Authorization Grant) was used for access token issuance. The
 *       information is represented by the {@link Workload} class.
 *       </p>
 *     </td>
 *   </tr>
 *   <tr>
 *     <td>{@code roles}</td>
 *     <td>array</td>
 *     <td>
 *       <p>
 *       A string array listing roles associated with the access token.
 *       This corresponds to the {@code roles} claim defined in RFC 9068.
 *       This property is available if Workload Authorization Grant (WAG) was
 *       used for access token issuance and the WAG assertion contained a
 *       {@code roles} claim.
 *       </p>
 *     </td>
 *   </tr>
 *   <tr>
 *     <td>{@code groups}</td>
 *     <td>array</td>
 *     <td>
 *       <p>
 *       A string array listing groups associated with the access token.
 *       This corresponds to the {@code groups} claim defined in RFC 9068.
 *       This property is available if Workload Authorization Grant (WAG) was
 *       used for access token issuance and the WAG assertion contained a
 *       {@code groups} claim.
 *       </p>
 *     </td>
 *   </tr>
 *   <tr>
 *     <td>{@code entitlements}</td>
 *     <td>array</td>
 *     <td>
 *       <p>
 *       A string array listing entitlements associated with the access token.
 *       This corresponds to the {@code entitlements} claim defined in RFC 9068.
 *       This property is available if Workload Authorization Grant (WAG) was
 *       used for access token issuance and the WAG assertion contained a
 *       {@code entitlements} claim.
 *       </p>
 *     </td>
 *   </tr>
```

From the class comment:

```java
 * Workload Authorization Grant (WAG) is supported since Authlete 3.0.41.
 * </p>
 *
 * <p>
```

```java
/**
 * The flag indicating whether Workload Authorization Grant (WAG) is
 * supported.
 *
 * @since 4.54
 * @since Authlete 3.0.41
 */
private boolean wagSupported;
```

```java
/**
 * Trusted Workload Identity Providers.
 *
 * @since 4.54
 * @since Authlete 3.0.41
 */
private WorkloadIdentityProvider[] workloadIdentityProviders;
```

```java
/**
 * The flag indicating whether the resource request parameter is optional
 * in workload authorization grant requests.
 *
 * @since 4.54
 * @since Authlete 3.0.41
 */
private boolean wagResourceOptional;
```

```java
/**
 * Get the flag indicating whether Workload Authorization Grant (WAG) is
 * supported.
 *
 * @return
 *        {@code true} if Workload Authorization Grant (WAG) is supported.
 *
 * @since 4.54
 * @since Authlete 3.0.41
 */
public boolean isWagSupported()
```

```java
/**
 * Set the flag indicating whether Workload Authorization Grant (WAG) is
 * supported.
 *
 * @param wagSupported
 *         {@code true} to support Workload Authorization Grant (WAG).
 *
 * @return
 *         {@code this} object.
 *
 * @since 4.54
 * @since Authlete 3.0.41
 */
public Service setWagSupported(boolean wagSupported)
```

```java
/**
 * Get the trusted Workload Identity Providers. This service accepts
 * Workload Authorization Grant (WAG) JWTs issued by the providers.
 *
 * @return
 *         Trusted Workload Identity Providers.
 *
 * @since 4.54
 * @since Authlete 3.0.41
 */
public WorkloadIdentityProvider[] getWorkloadIdentityProviders()
```

```java
/**
 * Set the trusted Workload Identity Providers. This service accepts
 * Workload Authorization Grant (WAG) JWTs issued by the providers.
 *
 * @param workloadIdentityProviders
 *         Trusted Workload Identity Providers.
 *
 * @return
 *         {@code this} object.
 *
 * @since 4.54
 * @since Authlete 3.0.41
 */
public Service setWorkloadIdentityProviders(WorkloadIdentityProvider[] workloadIdentityProviders)
```

```java
/**
 * Get the flag indicating whether the {@code resource} request parameter
 * is optional in workload authorization grant requests.
 *
 * @return
 *         {@code true} if the {@code resource} request parameter is
 *         optional in workload authorization grant requests.
 *
 * @since 4.54
 * @since Authlete 3.0.41
 */
public boolean isWagResourceOptional()
```

```java
/**
 * Set the flag indicating whether the {@code resource} request parameter
 * is optional in workload authorization grant requests.
 *
 * @param optional
 *         {@code true} to make the {@code resource} request parameter
 *         optional in workload authorization grant requests.
 *
 * @return
 *         {@code this} object.
 *
 * @since 4.54
 * @since Authlete 3.0.41
 */
public Service setWagResourceOptional(boolean optional)
```


## TokenResponse.java

`com.authlete.common.dto.TokenResponse`

From the class comment:

```java
 * <h3>{@link Action#JWT_BEARER JWT_BEARER}</b> + Workload Authorization Grant (Authlete 3.0.41 onwards)</h3>
 *
 * <p>
 * When the value of {@code "action"} is {@code "JWT_BEARER"} and the value of
 * {@code "wagUsed"} is {@code true}, it indicates that Workload Authorization
 * Grant (WAG) was used.
 * </p>
 *
 * <p>
 * In this case, Authlete issues an access token that is not associated with
 * any OAuth client but is associated with a workload (also referred to as
 * AI agent in the WAG context). Therefore, client information is not available,
 * but instead, workload information is available through the {@code workload}
 * property (see {@link #getWorkload()}).
 * </p>
 *
 * <p>
 * Most of the validation steps performed on Authlete side are the same as
 * those performed for usual JWT Authorization Grant. Additional validation
 * steps for WAG are as follows:
 * </p>
 *
 * <ol>
 * <li>Confirm that the {@code aud} claim in the assertion holds a single value
 *     (meaning that an error is reported if the value of the {@code aud} claim
 *     is a JSON array and the size of the array is 2 or greater).
 * <li>Confirm that the assertion contains the {@code iat} claim and the current
 *     time is equal to or after the time indicated by the claim.
 * <li>Confirm that the assertion contains the {@code jti} claim and its value
 *     is a JSON string.
 * <li>Confirm that the {@code iss} claim in the assertion matches the identifier
 *     of a registered Workload Identity Provider (see
 *     {@link Service#getWorkloadIdentityProviders()}).
 * <li>Confirm that the assertion contains the claim specified by the
 *     {@code tenantClaimName} property of the Workload Identity Provider (see
 *     {@link WorkloadIdentityProvider#getTenantClaimName()}). If the
 *     {@code tenantClaimName} is not set or an empty string, this check is not
 *     performed.
 * <li>Confirm that the value of the {@code nickname} claim is a JSON string if
 *     the assertion contains the claim.
 * <li>Confirm that the value of the {@code scope} claim is a JSON string if
 *     the assertion contains the claim.
 * <li>Verify the signature of the assertion.
 * </ol>
 *
 * <p>
 * The major behavior differences between usual JWT Authorization Grant and
 * Workload Authorization Grant are as follows:
 * </p>
 *
 * <ul>
 * <li>The signature of the assertion is verified.
 * <li>An access token is issued.
 * </ul>
 *
 * <p>
 * If {@code "action"} is {@code "JWT_BEARER"} and {@code "wagUsed"} is
 * {@code true}, you can construct a token response with the
 * {@code responseContent} like below:
 * </p>
 *
 * <pre style="border: solid 1px black; padding: 0.5em;">
 * HTTP/1.1 200 OK
 * Content-Type: application/json
 * Cache-Control: no-store
 * Pragma: no-cache
 *
 * <i>(The value returned from {@link #getResponseContent()})</i></pre>
 *
 * <hr>
```

```java
/**
 * The flag indicating whether Workload Authorization Grant was used.
 *
 * @since 4.54
 * @since Authlete 3.0.41
 */
private boolean wagUsed;
```

```java
/**
 * Workload-identifying information.
 *
 * @since 4.54
 * @since Authlete 3.0.41
 */
private Workload workload;
```

```java
/**
 * Get the flag indicating whether Workload Authorization Grant was used.
 *
 * <p>
 * If the token request succeeded and this property is {@code true},
 * information about the workload is available through the {@code workload}
 * property (see {@link #getWorkload()}).
 * </p>
 *
 * @return
 *         {@code true} if Workload Authorization Grant was used.
 *
 * @since 4.54
 * @since Authlete 3.0.41
 */
public boolean isWagUsed()
```

```java
/**
 * Set the flag indicating whether Workload Authorization Grant was used.
 *
 * @param used
 *         {@code true} to indicate that Workload Authorization Grant was
 *         used.
 *
 * @since 4.54
 * @since Authlete 3.0.41
 */
public void setWagUsed(boolean used)
```

```java
/**
 * Get the workload-identifying information.
 *
 * <p>
 * This information is available when the access token was issued using the
 * Workload Authorization Grant (WAG).
 * </p>
 *
 * @return
 *         The workload-identifying information.
 *
 * @since 4.54
 * @since Authlete 3.0.41
 */
public Workload getWorkload()
```

```java
/**
 * Set the workload-identifying information.
 *
 * <p>
 * This information is available when the access token was issued using the
 * Workload Authorization Grant (WAG).
 * </p>
 *
 * @param workload
 *         The workload-identifying information.
 *
 * @since 4.54
 * @since Authlete 3.0.41
 */
public void setWorkload(Workload workload)
```


## IntrospectionResponse.java

`com.authlete.common.dto.IntrospectionResponse`

```java
/**
 * Information about the workload.
 *
 * @since 4.54
 * @since Authlete 3.0.41
 */
private Workload workload;
```

```java
/**
 * The roles.
 *
 * @since 4.54
 * @since Authlete 3.0.41
 */
private String[] roles;
```

```java
/**
 * The groups.
 *
 * @since 4.54
 * @since Authlete 3.0.41
 */
private String[] groups;
```

```java
/**
 * The entitlements.
 *
 * @since 4.54
 * @since Authlete 3.0.41
 */
private String[] entitlements;
```

```java
/**
 * Get the workload to which the access token was issued.
 *
 * <p>
 * This property is available if Workload Authorization Grant (WAG) was
 * used for access token issuance.
 * </p>
 *
 * @return
 *         The workload to which the access token was issued.
 *
 * @since 4.54
 * @since Authlete 3.0.41
 */
public Workload getWorkload()
```

```java
/**
 * Set the workload to which the access token was issued.
 *
 * <p>
 * This property is available if Workload Authorization Grant (WAG) was
 * used for access token issuance.
 * </p>
 *
 * @param workload
 *         The workload to which the access token was issued.
 *
 * @since 4.54
 * @since Authlete 3.0.41
 */
public void setWorkload(Workload workload)
```

```java
/**
 * Get the roles associated with the access token. This corresponds to
 * the {@code roles} claim defined in RFC 9068.
 *
 * <p>
 * This property is available if Workload Authorization Grant (WAG) was
 * used for access token issuance and the WAG assertion contained a
 * {@code roles} claim.
 * </p>
 *
 * @return
 *         The roles associated with the access token.
 *
 * @since 4.54
 * @since Authlete 3.0.41
 */
public String[] getRoles()
```

```java
/**
 * Set the roles associated with the access token. This corresponds to
 * the {@code roles} claim defined in RFC 9068.
 *
 * <p>
 * This property is available if Workload Authorization Grant (WAG) was
 * used for access token issuance and the WAG assertion contained a
 * {@code roles} claim.
 * </p>
 *
 * @param roles
 *         The roles associated with the access token.
 *
 * @since 4.54
 * @since Authlete 3.0.41
 */
public void setRoles(String[] roles)
```

```java
/**
 * Get the groups associated with the access token. This corresponds to
 * the {@code groups} claim defined in RFC 9068.
 *
 * <p>
 * This property is available if Workload Authorization Grant (WAG) was
 * used for access token issuance and the WAG assertion contained a
 * {@code groups} claim.
 * </p>
 *
 * @return
 *         The groups associated with the access token.
 *
 * @since 4.54
 * @since Authlete 3.0.41
 */
public String[] getGroups()
```

```java
/**
 * Set the groups associated with the access token. This corresponds to
 * the {@code groups} claim defined in RFC 9068.
 *
 * <p>
 * This property is available if Workload Authorization Grant (WAG) was
 * used for access token issuance and the WAG assertion contained a
 * {@code groups} claim.
 * </p>
 *
 * @param groups
 *         The groups associated with the access token.
 *
 * @since 4.54
 * @since Authlete 3.0.41
 */
public void setGroups(String[] groups)
```

```java
/**
 * Get the entitlements associated with the access token. This corresponds to
 * the {@code entitlements} claim defined in RFC 9068.
 *
 * <p>
 * This property is available if Workload Authorization Grant (WAG) was
 * used for access token issuance and the WAG assertion contained a
 * {@code entitlements} claim.
 * </p>
 *
 * @return
 *         The entitlements associated with the access token.
 *
 * @since 4.54
 * @since Authlete 3.0.41
 */
public String[] getEntitlements()
```

```java
/**
 * Set the entitlements associated with the access token. This corresponds to
 * the {@code entitlements} claim defined in RFC 9068.
 *
 * <p>
 * This property is available if Workload Authorization Grant (WAG) was
 * used for access token issuance and the WAG assertion contained a
 * {@code entitlements} claim.
 * </p>
 *
 * @param entitlements
 *         The entitlements associated with the access token.
 *
 * @since 4.54
 * @since Authlete 3.0.41
 */
public void setEntitlements(String[] entitlements)
```

## TokenRequestHandler.java

`com.authlete.jaxrs.TokenRequestHandler` and `com.authlete.jakarta.TokenRequestHandler` have the same code:

```java
case JWT_BEARER:
    // Workload Authorization Grant (WAG)
    if (response.isWagUsed())
    {
        // 200 OK
        return ResponseUtil.ok(content, headers);
    }

    // Process the token request which uses the grant type
    // urn:ietf:params:oauth:grant-type:jwt-bearer (RFC 7523).
    return handleJwtBearer(response, headers);
```
