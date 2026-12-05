package modem4s.serial

/** A serial port name to match against the system's ports, e.g. `tty.usbmodem`
  * (found as `/dev/tty.usbmodem00000021`). A name starting with `/` is a path
  * and is used as it is. Never blank: the port is chosen by substring match,
  * and a blank name would match the first port of any kind.
  */
opaque type PortName = String

object PortName {
  val usbModem: PortName = "tty.usbmodem"

  def from(name: String): Either[String, PortName] =
    if name.trim.nonEmpty then Right(name.trim)
    else Left("Port name must not be blank")

  extension (p: PortName) {
    def value: String = p

    /** The port among `paths` (as serial4s lists them) this name stands for:
      * the path itself, or the first one that contains the name.
      */
    def find(paths: List[String]): Option[String] =
      if p.startsWith("/") then Some(p) else paths.find(_.contains(p))
  }
}
