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

  test("a port name matches the first port that contains it") {
    assertEquals(name("tty.usbmodem").find(ports), Some(ports(2)))
    assertEquals(name("cu.usbmodem").find(ports), Some(ports(1)))
    assertEquals(name("Bluetooth").find(ports), Some(ports(0)))
  }

  test("a name that matches nothing finds no port") {
    assertEquals(name("ttyUSB").find(ports), None)
    assertEquals(name("tty.usbmodem").find(Nil), None)
  }

  test("a name starting with / is a path and is used as it is") {
    assertEquals(
      name("/dev/ttyACM0").find(ports),
      Some("/dev/ttyACM0")
    )
  }

  test("the line settings are the modem's: 9600 8N1 unless told otherwise") {
    val line = SerialSettings(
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
