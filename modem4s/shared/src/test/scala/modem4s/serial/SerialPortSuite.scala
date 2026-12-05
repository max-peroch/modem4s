package modem4s.serial

import cats.effect.IO
import munit.CatsEffectSuite
import serial4s.Serial
import serial4s.settings.{BaudRate, CharSize, FlowControl, Parity, StopBits}

class SerialPortSuite extends CatsEffectSuite {

  private def name(s: String): PortName =
    PortName.from(s).fold(e => fail(e), identity)

  private val ports = List(
    "/dev/cu.Bluetooth-Incoming-Port",
    "/dev/cu.usbmodem00000021",
    "/dev/tty.usbmodem00000021"
  )

  test("a prefix ending in * matches the one port whose name starts with it") {
    assertEquals(name("tty.usbmodem*").find(ports), Right(ports(2)))
    assertEquals(name("cu.usbmodem*").find(ports), Right(ports(1)))
    assertEquals(name("cu.Bluetooth*").find(ports), Right(ports(0)))
  }

  test("a prefix two ports start with is ambiguous, not the first of them") {
    val two = List("/dev/tty.usbmodem1", "/dev/tty.usbmodem2")
    assertEquals(
      name("tty.usbmodem*").find(two),
      Left(SerialPortError.AmbiguousPort("tty.usbmodem*", two))
    )
  }

  test("a name matches a port named exactly so, or a path ending with it") {
    assertEquals(
      name("tty.usbmodem00000021").find(ports),
      Right(ports(2))
    )
    assertEquals(name("COM3").find(List("COM1", "COM3")), Right("COM3"))
  }

  test("a name that matches nothing finds no port") {
    assertEquals(
      name("ttyUSB*").find(ports),
      Left(SerialPortError.PortNotFound("ttyUSB*"))
    )
    assertEquals(
      name("tty.usbmodem").find(ports),
      Left(SerialPortError.PortNotFound("tty.usbmodem"))
    )
  }

  test("a name starting with / is a path and is used as it is") {
    assertEquals(name("/dev/ttyACM0").find(ports), Right("/dev/ttyACM0"))
  }

  test("COM1 opens COM1, and never COM10 when COM1 is not there") {
    assertEquals(name("COM1").find(List("COM1", "COM10")), Right("COM1"))
    assertEquals(
      name("COM1").find(List("COM10", "COM3")),
      Left(SerialPortError.PortNotFound("COM1"))
    )
  }

  test("a Web Serial name never opens the second adapter of the same kind") {
    assertEquals(
      name("usb:2341:0043").find(List("usb:2341:0043", "usb:2341:0043#2")),
      Right("usb:2341:0043")
    )
    assertEquals(
      name("usb:2341:0043").find(List("usb:2341:0043#2", "usb:0403:6001")),
      Left(SerialPortError.PortNotFound("usb:2341:0043"))
    )
  }

  test("an unsupported platform's reason is kept as text") {
    assertEquals(
      SerialPort
        .unsupported(serial4s.errors.PlatformError.Unsupported("no backend"))
        .getMessage,
      "Serial ports are not supported here: no backend"
    )
  }

  test("the line settings are passed to serial4s as they are") {
    val line = SerialSettings(
      portName = name("ttyACM0"),
      baudRate = BaudRate.B230400,
      dataBits = CharSize.Seven,
      parity = Parity.Even,
      stopBits = StopBits.Two,
      flowControl = FlowControl.Hardware
    ).line
    assertEquals(line.baudRate, BaudRate.B230400)
    assertEquals(line.charSize, CharSize.Seven)
    assertEquals(line.parity, Parity.Even)
    assertEquals(line.stopBits, StopBits.Two)
    assertEquals(line.flowControl, FlowControl.Hardware)
  }

  // Needs the C library of this machine: where serial4s is not supported
  // (see its README) this is skipped, not failed.
  test("serial4s binds here and lists this machine's serial ports") {
    Serial.make[IO].flatMap {
      case Left(unsupported) =>
        IO(assume(false, s"serial4s unsupported here: $unsupported"))
      case Right(serial) =>
        serial.list.map(listing => assert(listing.isRight, listing.toString))
    }
  }
}
