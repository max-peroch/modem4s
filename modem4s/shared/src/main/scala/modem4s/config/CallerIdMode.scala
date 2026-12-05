package modem4s.config

/** Maps to AT+VCID=<n> */
enum CallerIdMode(val n: Int) {
  case Off       extends CallerIdMode(0)
  case Formatted extends CallerIdMode(1)
  case Raw       extends CallerIdMode(2)
}
