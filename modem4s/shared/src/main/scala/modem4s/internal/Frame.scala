package modem4s.internal

import fs2.Chunk

/** A unit demultiplexed from the modem's byte stream by [[ModemFramer]]. */
private[modem4s] enum Frame {

  /** A complete, trimmed, non-empty response line (command mode), parsed once
    * here so nothing downstream parses it again.
    */
  case Line(text: String, response: AtResponse)

  /** A DLE-shielded event (either mode). */
  case Dle(event: DleEvent)

  /** Voice data, only between a voice CONNECT and DLE ETX. */
  case Audio(bytes: Chunk[Byte])
}
