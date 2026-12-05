package modem4s

import fs2.{Pipe, Stream}

/** The byte link to a modem. [[VoiceModem.apply]] opens a serial port;
  * [[VoiceModem.fromTransport]] takes any other link (a TCP bridge, an
  * in-memory fake in tests).
  *
  * `read` has a single subscriber and must fail, not end, when the link is
  * lost: an unplugged modem must not look like a quiet one. Any failure of
  * `read` or `write` surfaces as [[ModemError.PortFailed]], carrying the
  * transport's own error.
  */
trait ModemTransport[F[_]] {
  def read: Stream[F, Byte]
  def write: Pipe[F, Byte, Unit]
}
