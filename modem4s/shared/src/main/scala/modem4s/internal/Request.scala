package modem4s.internal

import modem4s.Operation
import modem4s.model.{DtmfDigit, PhoneNumber}

/** An operation asked of the modem through the public API. Guards (e.g. only
  * answer while Ringing) are checked by [[ModemCore]] when the request is
  * actually executed, not when it is submitted.
  */
private[modem4s] enum Request {
  case Answer
  case Hangup
  case Dial(number: PhoneNumber)

  /** A command allowed outside voice data (initialization, tones), on behalf of
    * `operation`.
    */
  case Send(cmd: AtCommand, operation: Operation)

  case StartVoice(session: VoiceSession)

  /** Ends the session (DLE ETX, then hang up) if the modem is still in voice
    * data, in whichever direction.
    */
  case EndVoice(session: VoiceSession)

  case Dtmf(digit: DtmfDigit)

  /** Half-duplex audio: from receiving to transmitting, within the session. */
  case Talk

  /** Half-duplex audio: from transmitting back to receiving. */
  case Listen
}
