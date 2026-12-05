package modem4s.serial

/** Which serial port to open, matched against the ports serial4s lists.
  *
  *   - A path (starting with `/`) is used as it is.
  *   - A name matches the port named exactly so, or whose path ends with it:
  *     `COM3`, `ttyACM0`, `usb:2341:0043` (Web Serial), `tty.usbmodem00000021`.
  *   - A prefix ends with `*` and matches the one port whose name starts with
  *     it: `tty.usbmodem*`. Several such ports are an error, not the first.
  *
  * A plain name is never matched by prefix: `COM1` must not open `COM10` when
  * `COM1` is not there. Never blank.
  */
opaque type PortName = String

object PortName {

  /** A USB modem on macOS (`/dev/tty.usbmodem…`). Other systems name the port
    * differently: Linux `ttyACM0`, Windows `COM3`.
    */
  val usbModem: PortName = "tty.usbmodem*"

  def from(name: String): Either[String, PortName] =
    if name.trim.nonEmpty && name.trim != "*" then Right(name.trim)
    else Left("Port name must not be blank")

  /** The name of a listed port, without the directory of a path. */
  private def baseName(port: String): String =
    port.substring(port.lastIndexOf('/') + 1)

  extension (p: PortName) {
    def value: String = p

    /** The port among `ports` this name stands for. */
    def find(ports: List[String]): Either[SerialPortError, String] =
      if p.startsWith("/") then Right(p)
      else if p.endsWith("*") then {
        val prefix = p.dropRight(1)
        ports.filter(port => baseName(port).startsWith(prefix)) match {
          case List(port) => Right(port)
          case Nil        => Left(SerialPortError.PortNotFound(p))
          case several    => Left(SerialPortError.AmbiguousPort(p, several))
        }
      } else
        ports
          .find(port => port == p || baseName(port) == p)
          .toRight(SerialPortError.PortNotFound(p))
  }
}
