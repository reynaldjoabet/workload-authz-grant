package wag.model

/** A claim and value that select one WIP among several sharing an issuer id (section 6.3). */
final case class DifferentiatingClaim(name: ClaimName, value: String) derives CanEqual
