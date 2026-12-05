package modem4s.tools

import cats.effect.{IO, IOApp}
import fs2.{Chunk, Stream}
import modem4s.{ModemEvent, ModemInstrumentation, ModemState, VoiceModem}
import modem4s.config.ModemConfig
import modem4s.model.DtmfDigit
import modem4s.serial.{PortName, SerialSettings}
import org.typelevel.log4cats.noop.NoOpFactory
import org.typelevel.log4cats.LoggerFactory
import serial4s.settings.BaudRate

import scala.concurrent.duration.*

/** Runs modem4s over the real serial path (serial4s) against a fake modem on a
  * pseudo-terminal: `scripts/fake-pty-modem.py` prints the port to give here.
  *
  * {{{
  * python3 -I scripts/fake-pty-modem.py > /tmp/fake.log &
  * PTY_PORT=$(head -1 /tmp/fake.log | cut -d' ' -f2) \
  *   sbt "modem4s/Test/runMain modem4s.tools.PtySmoke"
  * }}}
  *
  * Waits for the ring, answers, runs half-duplex audio (a second of speech, a
  * second and a half of quiet), sends DTMF 6, and hangs up. Not a unit test: it
  * needs the script running.
  */
object PtySmoke extends IOApp.Simple {

  private given LoggerFactory[IO] = NoOpFactory[IO]

  // 20 ms of 16-bit audio: silence, and a tone at half of full scale.
  private val quiet = Chunk.from(Array.fill[Byte](320)(0))
  private val loud  =
    Chunk.from(Array.tabulate[Byte](320)(i => if i % 2 == 0 then 0 else 0x40))

  private def say(msg: String): IO[Unit] = IO.println(s"[smoke] $msg")

  def run: IO[Unit] =
    for {
      path <- IO(sys.env.getOrElse("PTY_PORT", sys.error("set PTY_PORT")))
      port <- IO.fromEither(
        PortName.from(path).left.map(new RuntimeException(_))
      )
      serial = SerialSettings(portName = port, baudRate = BaudRate.B230400)
      config = ModemConfig.default
      _ <- VoiceModem[IO](serial, config, ModemInstrumentation.noop[IO]).use {
        m =>
          for {
            _ <- say("modem initialised; waiting for a ring")
            _ <- m.events
              .collect { case ModemEvent.RingDetected => () }
              .take(1)
              .compile
              .drain
            _ <- m.answer() >> say("answered")
            _ <- m.halfDuplexAudio().use { (rx, tx) =>
              val chunks = List.fill(50)(loud) ++ List.fill(75)(quiet)
              for {
                heard <- rx.chunks.map(_.size).compile.foldMonoid.start
                _     <- Stream
                  .emits(chunks)
                  .covary[IO]
                  .metered(20.millis)
                  .flatMap(Stream.chunk)
                  .through(tx)
                  .compile
                  .drain
                state <- m.state
                _ <- say(s"after the speech and the quiet, the modem is $state")
                _ <- m.sendDtmf(DtmfDigit.D6) >> say("DTMF 6 sent")
                _ <- heard.cancel
              } yield ()
            }
            _ <- say(s"session ended; state ${ModemState.Idle}")
          } yield ()
      }
      _ <- say("done")
    } yield ()
}
