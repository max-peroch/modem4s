package modem4s

import cats.{Eq, Show}
import cats.syntax.show.*
import modem4s.model.PhoneNumber

enum ModemState {
  case Idle
  case Ringing
  case Dialing(number: PhoneNumber)
  case OffHook
  case VoiceReceiving
  case VoiceTransmitting
  case VoiceDuplex

  /** Terminal: the modem stopped working (e.g. unplugged) and must be reopened.
    */
  case Failed(error: ModemError)
}

object ModemState {

  /** Structural: `ModemError` cases are case classes, so two `Failed` states
    * with the same error are equal.
    */
  given Eq[ModemState] = Eq.fromUniversalEquals

  given Show[ModemState] = Show.show {
    case Dialing(number) => show"Dialing($number)"
    case Failed(error)   => show"Failed($error)"
    case other           => other.toString
  }
}
