package modem4s.serial

import munit.FunSuite
import serial4s.settings.{BaudRate, CharSize, FlowControl, Parity, StopBits}

class SerialSettingsSuite extends FunSuite {

  test("PortName rejects blank names, which would match any port") {
    assert(PortName.from("").isLeft)
    assert(PortName.from("   ").isLeft)
    assert(PortName.from(" * ").isLeft)
    assertEquals(
      PortName.from(" tty.usbmodem* ").map(_.value),
      Right("tty.usbmodem*")
    )
  }

  test(
    "the line defaults to 230400 8N1 without flow control; the port is named"
  ) {
    val serial = SerialSettings(portName = PortName.usbModem)
    assertEquals(serial.portName.value, "tty.usbmodem*")
    assertEquals(serial.baudRate, BaudRate.B230400)
    assertEquals(serial.dataBits, CharSize.Eight)
    assertEquals(serial.stopBits, StopBits.One)
    assertEquals(serial.parity, Parity.NoParity)
    assertEquals(serial.flowControl, FlowControl.Off)
  }
}
