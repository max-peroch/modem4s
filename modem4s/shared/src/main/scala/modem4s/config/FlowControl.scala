package modem4s.config

/** AT+IFC=<local>,<remote>: how the modem and the host pace each other's serial
  * data. 0 none, 1 XON/XOFF, 2 RTS/CTS. The stored profile (reloaded by ATZ) is
  * RTS/CTS both ways on the USR5637.
  */
final case class FlowControl(local: Int = 0, remote: Int = 0)
