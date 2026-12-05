package modem4s.model

import cats.Show
import cats.syntax.show.*

/** The caller's number as reported by caller ID. Besides a number, V.253
  * reports `P` when the caller withheld it and `O` when it is unavailable (e.g.
  * out of area).
  */
enum CallerNumber {
  case Known(number: PhoneNumber)
  case Withheld
  case Unavailable

  /** Reported, but not something a [[PhoneNumber]] can hold. */
  case Unrecognized(raw: String)
}

object CallerNumber {

  def parse(raw: String): CallerNumber =
    raw.trim match {
      case "P" => Withheld
      case "O" => Unavailable
      case s   => PhoneNumber.from(s).fold(_ => Unrecognized(s), Known(_))
    }

  given Show[CallerNumber] = Show.show {
    case Known(number)     => number.show
    case Unrecognized(raw) => raw
    case other             => other.toString
  }
}
