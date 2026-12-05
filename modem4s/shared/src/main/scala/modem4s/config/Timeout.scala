package modem4s.config

import scala.concurrent.duration.FiniteDuration

/** A strictly positive duration. A zero or negative timeout would fire on the
  * first tick, so it is rejected when the config is read.
  */
opaque type Timeout = FiniteDuration

object Timeout {
  def from(d: FiniteDuration): Either[String, Timeout] =
    if d.length > 0 then Right(d)
    else Left(s"Timeout must be positive, got $d")

  /** For literals in this package's defaults. */
  private[config] def trusted(d: FiniteDuration): Timeout = d

  extension (t: Timeout) def value: FiniteDuration = t
}
