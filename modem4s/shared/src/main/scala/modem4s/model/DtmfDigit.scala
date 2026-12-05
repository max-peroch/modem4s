package modem4s.model

import cats.Show

enum DtmfDigit(val code: Char) {
  case D0   extends DtmfDigit('0')
  case D1   extends DtmfDigit('1')
  case D2   extends DtmfDigit('2')
  case D3   extends DtmfDigit('3')
  case D4   extends DtmfDigit('4')
  case D5   extends DtmfDigit('5')
  case D6   extends DtmfDigit('6')
  case D7   extends DtmfDigit('7')
  case D8   extends DtmfDigit('8')
  case D9   extends DtmfDigit('9')
  case A    extends DtmfDigit('A')
  case B    extends DtmfDigit('B')
  case C    extends DtmfDigit('C')
  case D    extends DtmfDigit('D')
  case Star extends DtmfDigit('*')
  case Hash extends DtmfDigit('#')
}

object DtmfDigit {

  private val byCode: Map[Char, DtmfDigit] =
    values.map(d => d.code -> d).toMap

  def fromChar(c: Char): Option[DtmfDigit] = byCode.get(c)

  /** Exactly one DTMF character: "6abc" is an error, not "6". */
  def from(s: String): Either[String, DtmfDigit] =
    s match {
      case s if s.length == 1 =>
        fromChar(s.head).toRight("Not a DTMF digit (0-9, A-D, *, #)")
      case _ => Left("Expected exactly one DTMF character (0-9, A-D, *, #)")
    }

  given Show[DtmfDigit] = Show.show(_.code.toString)
}
