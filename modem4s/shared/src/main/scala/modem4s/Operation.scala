package modem4s

import cats.Show

/** A [[VoiceModem]] operation, as named in the errors it can fail with. */
enum Operation(val description: String) {
  case Initialize    extends Operation("initialize")
  case Answer        extends Operation("answer")
  case Hangup        extends Operation("hang up")
  case Dial          extends Operation("dial")
  case SendDtmf      extends Operation("send DTMF")
  case SendTone      extends Operation("send a tone")
  case ReceiveAudio  extends Operation("receive audio")
  case TransmitAudio extends Operation("transmit audio")
  case DuplexAudio   extends Operation("start duplex audio")
}

object Operation {
  given Show[Operation] = Show.show(_.description)
}
