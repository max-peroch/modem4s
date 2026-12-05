package modem4s.config

import scala.concurrent.duration.*

/** A duration as the modem expects it in timer arguments: whole tenths of a
  * second, 0–255 (0–25.5 s), per V.253 (+VIT, +VSD).
  */
opaque type Tenths = Int

object Tenths {
  def from(d: FiniteDuration): Either[String, Tenths] = {
    val tenths = d.toMillis / 100
    if d.toMillis % 100 != 0 then
      Left(s"Duration must be a whole number of tenths of a second, got $d")
    else if tenths < 0 || tenths > 255 then
      Left(s"Duration must be 0–25.5 s for the modem, got $d")
    else Right(tenths.toInt)
  }

  /** For literals in this package's defaults. */
  private[config] def trusted(tenths: Int): Tenths = tenths

  extension (t: Tenths) {
    def value: Int               = t
    def duration: FiniteDuration = (t * 100).millis
  }
}
