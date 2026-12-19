package wag.server.registration

import com.nimbusds.jwt.JWTClaimsSet
import scala.util.Try

import wag.Wag
import wag.model.*

/** The set of WIP registrations an AS trusts.
  *
  * The draft says the AS MUST ensure an assertion can match at most one registration (section 6.1). This is enforced
  * when the set is built: registrations that share an issuer id must all name the same differentiating claim, with
  * distinct values.
  */
final class WipRegistrations private (all: List[WipRegistration]) {

  def list: List[WipRegistration] = all

  /** Every registration this claims set matches: same `iss` (simple string comparison) and, if the registration names a
    * differentiating claim, that claim with the registered value.
    */
  def matching(claims: JWTClaimsSet): List[WipRegistration] = {
    val iss = Option(claims.getIssuer)
    all.filter { reg =>
      iss.contains(reg.issuer.value) && reg.differentiatingClaim.forall { t =>
        stringClaim(claims, t.name).contains(t.value)
      }
    }
  }

  private def stringClaim(claims: JWTClaimsSet, name: ClaimName): Option[String] =
    Try(Option(claims.getStringClaim(name.value))).toOption.flatten
}

object WipRegistrations {

  def of(registrations: WipRegistration*): Either[String, WipRegistrations] = {
    val regs   = registrations.toList
    val dupIds = regs.groupBy(_.id).collect { case (id, rs) if rs.sizeIs > 1 => id.value }
    if (dupIds.nonEmpty) Left(s"duplicate registration ids: ${dupIds.mkString(", ")}")
    else
      regs.collectFirst(Function.unlift(checkOne)) match {
        case Some(err) => Left(err)
        case None      => checkSharedIssuers(regs).map(_ => new WipRegistrations(regs))
      }
  }

  def unsafe(registrations: WipRegistration*): WipRegistrations =
    of(registrations*).fold(e => throw new IllegalArgumentException(e), identity)

  private def checkOne(reg: WipRegistration): Option[String] =
    // https JWK Set URLs and a positive agent cap are guaranteed by their types.
    reg.differentiatingClaim.collect {
      case t if Wag.ReservedClaims.contains(t.name.value) => s"${reg.id}: ${t.name} cannot be a differentiating claim"
    }

  private def checkSharedIssuers(regs: List[WipRegistration]): Either[String, Unit] = {
    val problems = regs.groupBy(_.issuer).toList.flatMap { case (issuer, group) =>
      if (group.sizeIs == 1) Nil
      else {
        val claims = group.map(_.differentiatingClaim)
        if (claims.exists(_.isEmpty))
          List(s"$issuer is shared by several registrations; each one must name a differentiating claim")
        else {
          val named = claims.flatten
          if (named.map(_.name).distinct.sizeIs > 1)
            List(s"$issuer: registrations must all use the same differentiating claim")
          else if (named.map(_.value).distinct.sizeIs < named.size)
            List(s"$issuer: two registrations have the same differentiating value")
          else Nil
        }
      }
    }
    if (problems.isEmpty) Right(()) else Left(problems.mkString("; "))
  }
}
