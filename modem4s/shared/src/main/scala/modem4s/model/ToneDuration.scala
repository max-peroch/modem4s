package modem4s.model

import cats.Show

import scala.concurrent.duration.*

/** How long `+VTS` plays a tone, in the modem's unit: hundredths of a second,
  * 0–400 (0–4 s). Both confirmed on a USR5637: `AT+VTS=?` reports `(0-400)`,
  * and a duration of 100 plays for one second.
  */
opaque type ToneDuration = Int

object ToneDuration {

  def from(d: FiniteDuration): Either[String, ToneDuration] = {
    val hundredths = d.toMillis / 10
    if d.toMillis % 10 != 0 then
      Left(s"Tone duration must be whole hundredths of a second, got $d")
    else if hundredths < 0 || hundredths > 400 then
      Left(s"Tone duration must be 0–4 s, got $d")
    else Right(hundredths.toInt)
  }

  /** For literals in this library's defaults. */
  private[modem4s] def trusted(d: FiniteDuration): ToneDuration =
    (d.toMillis / 10).toInt

  given Show[ToneDuration] = Show.show(t => s"${t * 10} ms")

  extension (t: ToneDuration) {
    def hundredths: Int          = t
    def duration: FiniteDuration = (t * 10).millis
  }
}
