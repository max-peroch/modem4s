package modem4s.config

import scala.compiletime.error

opaque type Gain = Int

object Gain {
  val min: Gain     = 0
  val max: Gain     = 255
  val default: Gain = 128

  inline def apply(inline n: Int): Gain =
    inline if n >= 0 && n <= 255 then n
    else error("Gain must be 0-255")

  def from(n: Int): Either[String, Gain] =
    if n >= 0 && n <= 255 then Right(n)
    else Left(s"Gain must be 0-255, got $n")

  extension (g: Gain) def value: Int = g
}
