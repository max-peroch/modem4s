package modem4s.config

/** Bitmask for AT+VEM=<mask>: controls which inline DLE events the modem
  * reports. Individual bits correspond to event classes per V.253 §9.
  */
opaque type EventMask = Int

object EventMask {
  val none: EventMask    = 0x00
  val dtmf: EventMask    = 0x01
  val tones: EventMask   = 0x02
  val silence: EventMask = 0x04
  val calling: EventMask = 0x08
  val hook: EventMask    = 0x10
  val all: EventMask     = dtmf | tones | silence | calling | hook

  def from(bits: Int): Either[String, EventMask] =
    if bits >= 0 then Right(bits)
    else Left(s"Event mask must be non-negative, got $bits")

  extension (m: EventMask) {
    def value: Int                     = m
    def |(other: EventMask): EventMask = m | other
    def &(other: EventMask): EventMask = m & other
  }
}
