package modem4s

import cats.Show

/** A final result code that fails the command it answers (V.250 §5.7). */
enum FailureCode(val text: String) {
  case Error     extends FailureCode("ERROR")
  case Busy      extends FailureCode("BUSY")
  case NoCarrier extends FailureCode("NO CARRIER")
  case NoAnswer  extends FailureCode("NO ANSWER")
}

object FailureCode {
  given Show[FailureCode] = Show.show(_.text)
}
