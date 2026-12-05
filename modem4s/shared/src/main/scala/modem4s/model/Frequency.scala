package modem4s.model

import cats.Show

import scala.compiletime.error

/** A tone frequency in Hz for use with AT+VTS. Valid range per V.253: 0-3999
  * Hz.
  */
opaque type Frequency = Int

object Frequency {
  val dtmfRowLow: Frequency  = 697
  val dtmfRowHigh: Frequency = 1633
  val cng: Frequency         = 1100
  val ced: Frequency         = 2100
  val busy: Frequency        = 480

  inline def apply(inline hz: Int): Frequency =
    inline if hz >= 0 && hz <= 3999 then hz
    else error("Frequency must be 0-3999 Hz")

  def from(hz: Int): Either[String, Frequency] =
    if hz >= 0 && hz <= 3999 then Right(hz)
    else Left(s"Frequency must be 0-3999 Hz, got $hz")

  given Show[Frequency] = Show.show(hz => s"$hz Hz")

  extension (f: Frequency) def hz: Int = f
}
