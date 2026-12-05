package modem4s.tools

import cats.effect.{IO, IOApp}
import modem4s.{ModemInstrumentation, VoiceModem}
import modem4s.config.ModemConfig
import modem4s.serial.{PortName, SerialSettings}
import org.typelevel.log4cats.LoggerFactory
import org.typelevel.log4cats.noop.NoOpFactory
import serial4s.settings.BaudRate

/** Opens the real modem through serial4s at 230400 baud, runs the library's
  * initialisation (ATZ, AT+FCLASS=8, ...), prints the state and closes it. The
  * port is the default one (`tty.usbmodem`), and must be free.
  *
  * {{{
  * sbt "modem4s/Test/runMain modem4s.tools.OpenModem"
  * }}}
  */
object OpenModem extends IOApp.Simple {

  private given LoggerFactory[IO] = NoOpFactory[IO]

  def run: IO[Unit] =
    VoiceModem[IO](
      SerialSettings(portName = PortName.usbModem, baudRate = BaudRate.B230400),
      ModemConfig.default,
      ModemInstrumentation.noop[IO]
    ).use(m =>
      m.state.flatMap(s => IO.println(s"[open] initialised; state $s"))
    ).flatMap(_ => IO.println("[open] closed"))
}
