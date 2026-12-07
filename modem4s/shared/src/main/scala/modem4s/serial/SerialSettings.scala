package modem4s.serial

import serial4s.settings.{BaudRate, CharSize, FlowControl, Parity, StopBits}

/** Which serial port the modem is on, and how to talk to it. The line settings
  * are serial4s's; the port is found by name (see [[PortName]]), and has no
  * default: each system names its ports its own way.
  *
  * `flowControl` is the serial line's own (RTS/CTS or XON/XOFF), not the
  * modem's `+IFC` ([[modem4s.config.FlowControl]]): the USB serial port of the
  * USR5637 has no real RTS/CTS lines.
  *
  * `baudRate` is only nominal on a USB modem.
  */
final case class SerialSettings(
    portName: PortName,
    baudRate: BaudRate = BaudRate.B230400,
    dataBits: CharSize = CharSize.Eight,
    stopBits: StopBits = StopBits.One,
    parity: Parity = Parity.NoParity,
    flowControl: FlowControl = FlowControl.Off
) {

  /** The line settings, as serial4s opens a port with them. */
  private[modem4s] def line: serial4s.settings.SerialSettings =
    serial4s.settings.SerialSettings(
      baudRate = baudRate,
      charSize = dataBits,
      parity = parity,
      stopBits = stopBits,
      flowControl = flowControl
    )
}
