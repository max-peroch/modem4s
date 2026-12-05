package modem4s.internal

import modem4s.model.{CallerIdInfo, CallerNumber}

private[modem4s] enum AtResponse {
  case Ok
  case Error
  case Connect
  case NoCarrier
  case Busy
  case NoAnswer
  case Ring
  case VoiceData                        // CONNECT VOICE or similar
  case Info(line: String)               // intermediate result, e.g. +VCID:
  case CallerIdLine(info: CallerIdInfo) // parsed +VCID
}

private[modem4s] object AtResponse {
  private val callerIdNumRe  = """\+VCID:\s*(\S+)""".r
  private val callerIdNameRe = """\+VCID:\s*(\S+)\s+(.+)""".r

  /** Result codes are ASCII: upper-cased without a locale, which Scala.js does
    * not have (and which would turn `i` into a dotted `İ` in Turkish).
    */
  private def asciiUpper(s: String): String =
    s.map(c => if c >= 'a' && c <= 'z' then (c - ('a' - 'A')).toChar else c)

  def parse(line: String): AtResponse =
    asciiUpper(line.trim) match {
      case "OK"            => Ok
      case "ERROR"         => Error
      case "CONNECT"       => Connect
      case "CONNECT VOICE" => VoiceData
      case "NO CARRIER"    => NoCarrier
      case "BUSY"          => Busy
      case "NO ANSWER"     => NoAnswer
      case "RING"          => Ring
      case _               =>
        line.trim match {
          case callerIdNameRe(num, name) =>
            CallerIdLine(
              CallerIdInfo(CallerNumber.parse(num), Some(name.trim))
            )
          case callerIdNumRe(num) =>
            CallerIdLine(CallerIdInfo(CallerNumber.parse(num), None))
          case _ => Info(line.trim)
        }
    }
}
