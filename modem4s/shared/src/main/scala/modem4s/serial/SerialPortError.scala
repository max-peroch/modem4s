package modem4s.serial

import scala.util.control.NoStackTrace

/** Why the modem's serial port could not be opened. What goes wrong once it is
  * open, and a port that exists but refuses to open, are serial4s's own errors
  * (`SerialException`).
  */
enum SerialPortError(msg: String)
    extends RuntimeException(msg)
    with NoStackTrace {

  /** No port on this machine has a name matching `portName`. */
  case PortNotFound(portName: String)
      extends SerialPortError(s"Serial port not found: $portName")

  /** Several ports contain `portName` and none is named exactly so: name the
    * one to use.
    */
  case AmbiguousPort(portName: String, candidates: List[String])
      extends SerialPortError(
        s"Serial port name $portName matches ${candidates.mkString(", ")}"
      )

  /** serial4s cannot work on this machine (a platform it does not support). */
  case Unsupported(reason: String)
      extends SerialPortError(s"Serial ports are not supported here: $reason")
}
