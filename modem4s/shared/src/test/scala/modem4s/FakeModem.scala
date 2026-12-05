package modem4s

import cats.effect.{IO, Ref}
import cats.effect.std.Queue
import cats.syntax.all.*
import fs2.{Chunk, Pipe, Stream}

import java.nio.charset.StandardCharsets

/** A modem at the far end of an in-memory [[ModemTransport]], for testing the
  * shell without hardware. It answers each AT command with `respond` (OK by
  * default, CONNECT to a voice-data command, which also enters voice data),
  * records what the host sent, and lets a test push bytes or cut the link.
  */
final class FakeModem private (
    toHost: Queue[IO, Either[Throwable, Chunk[Byte]]],
    rx: Ref[IO, FakeModem.Rx],
    received: Ref[IO, FakeModem.Received],
    respond: String => String
) extends ModemTransport[IO] {
  import FakeModem.*

  val read: Stream[IO, Byte] =
    Stream.fromQueueUnterminated(toHost).rethrow.unchunks

  val write: Pipe[IO, Byte, Unit] =
    _.chunks.foreach(_.traverse_(onByte))

  /** Send `line` to the host as a modem response line. */
  def sendLine(line: String): IO[Unit] = sendText(s"\r\n$line\r\n")

  def sendBytes(bytes: Byte*): IO[Unit] =
    toHost.offer(Right(Chunk.from(bytes)))

  /** The link fails, as an unplugged USB modem does. */
  def unplug: IO[Unit] =
    toHost.offer(Left(FakeModem.Unplugged))

  def commands: IO[Vector[String]] = received.get.map(_.commands)
  def audio: IO[Vector[Byte]]      = received.get.map(_.audio)

  private def sendText(text: String): IO[Unit] =
    toHost.offer(Right(Chunk.array(text.getBytes(StandardCharsets.US_ASCII))))

  /** The modem's loop and a voice session's transmitter both write, so the next
    * state is decided atomically and its effect run afterwards.
    */
  private def onByte(b: Byte): IO[Unit] =
    rx.modify(step(_, b)).flatten

  private def step(state: Rx, b: Byte): (Rx, IO[Unit]) =
    state match {
      case Rx.Command(line) if b == '\r' =>
        val reply = respond(line)
        // Voice data starts with the CONNECT, before the host can answer it.
        val next =
          if reply == "CONNECT" then Rx.Voice(false, line)
          else Rx.Command("")
        (
          next,
          record(r => r.copy(commands = r.commands :+ line)) >> sendLine(reply)
        )
      case Rx.Command(line) =>
        (Rx.Command(line + b.toChar), IO.unit)
      case Rx.Voice(false, command) if b == DLE =>
        (Rx.Voice(true, command), IO.unit)
      case Rx.Voice(false, _) =>
        (state, record(r => r.copy(audio = r.audio :+ b)))
      // DLE DLE: a literal 0x10 audio byte.
      case Rx.Voice(true, command) if b == DLE =>
        (
          Rx.Voice(false, command),
          record(r => r.copy(audio = r.audio :+ DLE))
        )
      // The host leaves voice data. Like the USR5637, a receive ends only with
      // DLE ! and transmit and duplex only with DLE ETX (the other code is
      // ignored, and a receive goes on streaming); then a little more audio if
      // it was receiving, a bare OK (split across reads), and no DLE ETX.
      case Rx.Voice(true, command) if ends(command, b) =>
        (
          Rx.Command(""),
          sendBytes(1, 2, 3, 4).whenA(command != "AT+VTX") >>
            sendText("\r\nO") >> sendText("K\r\n")
        )
      // Any other DLE code is ignored: DLE <digit> never reached a door intercom
      // on the USR5637.
      case Rx.Voice(true, command) =>
        (Rx.Voice(false, command), IO.unit)
    }

  private def record(f: Received => Received): IO[Unit] = received.update(f)
}

object FakeModem {

  /** How the fake link fails when unplugged (serial4s, JVM-only, would fail
    * with `SerialException.Read`).
    */
  case object Unplugged
      extends RuntimeException("modem unplugged")
      with scala.util.control.NoStackTrace

  private val DLE: Byte = 0x10
  private val ETX: Byte = 0x03

  private enum Rx {
    case Command(line: String)
    case Voice(afterDle: Boolean, command: String)
  }

  private final case class Received(
      commands: Vector[String],
      audio: Vector[Byte]
  )

  private val Bang: Byte = '!'

  /** Whether `code`, after a DLE, ends the voice data `command` started. */
  private def ends(command: String, code: Byte): Boolean =
    if command == "AT+VRX" then code == Bang else code == ETX

  private val voiceCommands = Set("AT+VRX", "AT+VTX", "AT+VTR")

  val defaultResponse: String => String =
    cmd => if voiceCommands(cmd) then "CONNECT" else "OK"

  def apply(respond: String => String = defaultResponse): IO[FakeModem] =
    (
      Queue.unbounded[IO, Either[Throwable, Chunk[Byte]]],
      Ref.of[IO, Rx](Rx.Command("")),
      Ref.of[IO, Received](Received(Vector.empty, Vector.empty))
    ).mapN(new FakeModem(_, _, _, respond))
}
