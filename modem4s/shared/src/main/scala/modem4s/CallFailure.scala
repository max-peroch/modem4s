package modem4s

import cats.Show

/** Why an outgoing call never connected. */
enum CallFailure {
  case Busy, NoCarrier, NoAnswer
}

object CallFailure {
  given Show[CallFailure] = Show.fromToString
}
