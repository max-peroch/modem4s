package modem4s.config

/** `AT+IFC=<local>,<remote>`: how the modem and the host pace each other's
  * serial data (V.250 §6.2.12). The stored profile (reloaded by ATZ) is RTS/CTS
  * both ways on the USR5637.
  *
  * @param local
  *   how the host stops the modem sending (DTE by DCE)
  * @param remote
  *   how the modem stops the host sending (DCE by DTE)
  */
final case class FlowControl(
    local: FlowControl.Mode = FlowControl.Mode.Off,
    remote: FlowControl.Mode = FlowControl.Mode.Off
)

object FlowControl {

  /** One direction's pacing, with the number `+IFC` takes for it. */
  enum Mode(val code: Int) {
    case Off      extends Mode(0)
    case Software extends Mode(1) // XON/XOFF (DC1/DC3)
    case Hardware extends Mode(2) // RTS/CTS (circuits 105/106)
  }
}
