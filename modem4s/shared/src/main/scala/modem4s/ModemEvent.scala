package modem4s

import cats.Show
import cats.syntax.show.*
import modem4s.model.{CallerIdInfo, DtmfDigit}

enum ModemEvent {
  case StateChanged(from: ModemState, to: ModemState)

  /** Emitted for every ring, even when the state is already Ringing — so a
    * subscriber that missed the first ring still hears the next one.
    */
  case RingDetected
  case DtmfReceived(digit: DtmfDigit)
  case AnswerToneDetected
  case BusyDetected
  case FaxCallingToneDetected
  case DataCallingToneDetected
  case SilenceDetected
  case RemoteHangup
  case CallConnected
  case CallFailed(reason: CallFailure)
  case CallerIdReceived(info: CallerIdInfo)
}

object ModemEvent {
  given Show[ModemEvent] = Show.show {
    case StateChanged(from, to) => show"StateChanged($from → $to)"
    case DtmfReceived(digit)    => show"DtmfReceived($digit)"
    case CallFailed(reason)     => show"CallFailed($reason)"
    case CallerIdReceived(info) => show"CallerIdReceived($info)"
    case other                  => other.toString
  }
}
