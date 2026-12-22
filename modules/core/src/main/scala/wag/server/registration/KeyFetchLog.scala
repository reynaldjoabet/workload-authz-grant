package wag.server.registration

import java.time.Instant

import wag.model.{HttpsUrl, VerificationKeys}

/** A line to log about fetching a WIP's keys, whichever logging library writes it. */
private[wag] final case class KeyFetchLog(level: KeyFetchLog.Level, message: String, context: Map[String, String])

private[wag] object KeyFetchLog {

  enum Level derives CanEqual {
    case Info, Warn, Error
  }

  def noKeysLeft(reg: WipRegistration, error: String): KeyFetchLog =
    line(
      reg,
      Level.Error,
      s"Fetching the keys of WIP registration ${reg.id} failed, and no earlier keys are usable: its token requests " +
        s"fail with temporarily_unavailable until a fetch works. $error"
    )

  def usingStaleKeys(reg: WipRegistration, error: String, fetchedAt: Instant): KeyFetchLog =
    line(
      reg,
      Level.Warn,
      s"Fetching the keys of WIP registration ${reg.id} failed; still using the keys fetched at $fetchedAt. $error"
    )

  def recovered(reg: WipRegistration): KeyFetchLog =
    line(reg, Level.Info, s"Fetched the keys of WIP registration ${reg.id} again after a failure")

  def weakKeysIgnored(reg: WipRegistration, url: HttpsUrl, count: Int): KeyFetchLog =
    line(
      reg,
      Level.Warn,
      s"Ignored $count RSA key(s) under ${VerificationKeys.MinRsaBits} bits in the JWK Set of WIP registration " +
        s"${reg.id} at $url"
    )

  private def line(reg: WipRegistration, level: Level, message: String): KeyFetchLog =
    KeyFetchLog(level, message, Map("registration" -> reg.id, "issuer" -> reg.issuer))
}
