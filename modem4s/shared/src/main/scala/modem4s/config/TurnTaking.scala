package modem4s.config

import scala.concurrent.duration.*

/** How half-duplex audio decides whose turn it is: the modem listens to the far
  * end until the audio to be sent is speech, talks for as long as it goes on,
  * and goes back to listening once it has stopped for a while.
  *
  * @param threshold
  *   audio at or above this level counts as speech
  * @param onset
  *   speech must go on this long before the modem turns to talk, so a click
  *   does not cut off the far end's audio
  * @param hold
  *   how long the audio must stay quiet before the modem listens again; each
  *   switch costs about 0.3 s of received of audio, so this is longer than a
  *   pause between words
  */
final case class TurnTaking(
    threshold: Dbfs = Dbfs.trusted(-45),
    onset: Timeout = Timeout.trusted(60.millis),
    hold: Timeout = Timeout.trusted(600.millis)
)
