package modem4s.config

/** A level in dB relative to full scale: 0 is the loudest a sample can be,
  * anything quieter is negative. A positive level is meaningless, and below
  * -120 dBFS nothing is left in 16-bit audio.
  */
opaque type Dbfs = Double

object Dbfs {
  def from(level: Double): Either[String, Dbfs] =
    if level.isNaN || level > 0 || level < -120 then
      Left(s"Level must be between -120 and 0 dBFS, got $level")
    else Right(level)

  /** For literals in this package's defaults. */
  private[config] def trusted(level: Double): Dbfs = level

  extension (d: Dbfs) def value: Double = d
}
