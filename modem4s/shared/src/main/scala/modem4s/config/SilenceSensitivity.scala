package modem4s.config

import scala.compiletime.error

/** Silence detection sensitivity for AT+VSD=<sensitivity>,<hangover>. Valid
  * range: 0 (disabled) to 31 (most sensitive).
  */
opaque type SilenceSensitivity = Int

object SilenceSensitivity {
  val disabled: SilenceSensitivity = 0
  val default: SilenceSensitivity  = 16

  inline def apply(inline n: Int): SilenceSensitivity =
    inline if n >= 0 && n <= 31 then n
    else error("SilenceSensitivity must be 0-31")

  def from(n: Int): Either[String, SilenceSensitivity] =
    if n >= 0 && n <= 31 then Right(n)
    else Left(s"SilenceSensitivity must be 0-31, got $n")

  extension (s: SilenceSensitivity) def value: Int = s
}
