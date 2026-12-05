package modem4s.internal

import cats.effect.*
import cats.effect.std.Queue
import cats.syntax.all.*
import fs2.concurrent.{Channel, Topic}
import fs2.{Chunk, Stream}
import modem4s.{
  CallerTrace,
  ModemTransport,
  ModemError,
  ModemEvent,
  ModemInstrumentation,
  ModemState
}
import modem4s.config.ModemConfig
import org.typelevel.log4cats.{Logger, LoggerFactory}

import scala.concurrent.duration.*

/** The modem as one fs2 pipeline:
  *
  * {{{
  * control frames ┐
  * requests       ├─ merge ─ stamp time ─ mapAccumulate(ModemCore) ─ perform
  * ticks          ┘                        (pure fold)                outputs
  * }}}
  *
  * The core runs inside a pure `mapAccumulate`: the model is the fold's
  * accumulator and exists nowhere else. The stream emits the state after each
  * input, so [[states]] can be held as a `Signal`; the state is emitted before
  * that input's outputs are performed, so anyone reacting to an event already
  * sees the new state.
  *
  * Voice audio never enters the pipeline: [[ModemFramer]] separates it in-band
  * and [[route]] hands it straight to the active session's sink. The framer's
  * state is a `Ref` rather than a fold so that writing DLE ETX can mark it
  * [[ModemFramer.Mode.Leaving]] before the modem's reply can be read.
  *
  * `suspended` is set while a voice session is paused (e.g. for a DTMF tone):
  * its sink then stays open over the end of voice data, and the transmitter
  * drops what it is given. The resume logs how long the pause took and what it
  * dropped.
  *
  * `droppedAudio` counts received-audio bytes the session's sink had no room
  * for since the last `modem.audio-dropped` log.
  */
private[modem4s] final class ModemLoop[F[_]: Async: LoggerFactory](
    port: ModemTransport[F],
    cfg: ModemConfig,
    requests: Channel[F, (Request, ModemLoop.Caller[F])],
    events: Topic[F, ModemEvent],
    audioSink: Ref[F, Option[Queue[F, Option[Chunk[Byte]]]]],
    suspended: Ref[F, Option[ModemLoop.Suspension]],
    instrumentation: ModemInstrumentation[F],
    framer: Ref[F, ModemFramer.State],
    droppedAudio: Ref[F, Long]
) {
  import ModemLoop.{Caller, audioSinkCapacity, unroutedShown}
  private type Reply = Caller[F]

  private val logger: Logger[F] =
    LoggerFactory[F].getLoggerFromClass(classOf[ModemLoop[F]])

  def states: Stream[F, ModemState] =
    inputs
      .evalMap(input => Clock[F].monotonic.map(now => (now, input)))
      .mapAccumulate(CoreModel.initial[Reply]) { case (model, (now, in)) =>
        ModemCore.step(cfg, model, now, in)
      }
      .flatMap { case (model, outputs) =>
        Stream.emit(model.state) ++ Stream.exec(outputs.traverse_(perform))
      }
      // Only actual changes: ticks alone would otherwise set the signal five
      // times a second. (exec emits nothing, so the state-before-outputs
      // order above is kept.)
      .changes
      .concurrently(droppedAudioRate)

  /** Logs `modem.audio-dropped` each second the sink overflowed: received audio
    * its reader didn't keep up with, and which never reached it.
    */
  private def droppedAudioRate: Stream[F, Nothing] =
    Stream
      .awakeEvery[F](1.second)
      .evalMap(_ => droppedAudio.getAndSet(0L))
      .evalMap(n =>
        logger.info(s"modem.audio-dropped dropped_bytes=$n").whenA(n > 0)
      )
      .drain

  private def inputs: Stream[F, CoreInput[Reply]] =
    control
      .merge(requests.stream.map(CoreInput.Submit(_, _)))
      .merge(Stream.awakeEvery[F](ModemLoop.tickInterval).as(CoreInput.Tick))

  /** Control inputs from the port; audio frames are routed away here. */
  private def control: Stream[F, CoreInput[Reply]] =
    port.read.chunks
      .evalMap(chunk =>
        framer.modify { s =>
          val (next, frames) = ModemFramer.step(s, chunk)
          (next, (s.mode, chunk, frames))
        }
      )
      // Only command-mode bytes are logged; building the escaped string for
      // every audio chunk would cost more than the audio itself.
      .evalTap { case (mode, chunk, _) =>
        if mode == ModemFramer.Mode.Command then
          logger.debug(s"modem.read bytes=${escape(chunk)}")
        else Async[F].unit
      }
      .flatMap { case (_, _, frames) => Stream.emits(frames) }
      .evalMapFilter(route)

  private def route(frame: Frame): F[Option[CoreInput[Reply]]] =
    frame match {
      case Frame.Audio(bytes) =>
        instrumentation.audioReceived(bytes.size) >>
          audioSink.get
            .flatMap {
              case Some(sink) => deliver(sink, bytes)
              // Nobody is reading: typically the modem's last audio after a
              // voice session ends, before its OK.
              case None => logger.debug(unrouted(bytes))
            }
            .as(None)
      case Frame.Dle(DleEvent.EndOfTransmission) =>
        suspended.get
          .flatMap(paused =>
            audioSink.get
              .flatMap(_.traverse_(_.offer(None)))
              .unlessA(paused.isDefined)
          )
          .as(Some(CoreInput.Dle(DleEvent.EndOfTransmission)))
      case Frame.Dle(ev)              => Async[F].pure(Some(CoreInput.Dle(ev)))
      case Frame.Line(text, response) =>
        Async[F].pure(Some(CoreInput.Line(text, response)))
    }

  /** The sink is a circular buffer that would silently drop its oldest chunk
    * when full; that chunk is taken out here instead, so its bytes can be
    * counted, since nothing else would notice.
    */
  private def deliver(
      sink: Queue[F, Option[Chunk[Byte]]],
      bytes: Chunk[Byte]
  ): F[Unit] =
    sink.size.flatMap(n =>
      (sink.tryTake.flatMap { oldest =>
        val size = oldest.flatten.fold(0)(_.size)
        droppedAudio.update(_ + size)
      } >> instrumentation.audioDropped).whenA(n >= audioSinkCapacity)
    ) >> sink.offer(Some(bytes))

  private def perform(out: CoreOutput[Reply]): F[Unit] =
    out match {
      // Leaving is marked before the end of voice data goes out, so it
      // precedes the reply.
      case CoreOutput.Write(play: AtCommand.PlayDigit) =>
        playAtSpeed(play)
      case CoreOutput.Write(cmd) =>
        framer
          .update(ModemFramer.leaving)
          .whenA(
            cmd == AtCommand.LeaveVoice || cmd == AtCommand.LeaveReceive
          ) >>
          write(Chunk.array(cmd.bytes))
      case CoreOutput.SuspendAudio =>
        Clock[F].monotonic.flatMap(now =>
          suspended.set(Some(ModemLoop.Suspension(now, droppedBytes = 0L)))
        )
      case CoreOutput.ResumeAudio =>
        (suspended.getAndSet(None), Clock[F].monotonic).flatMapN {
          (paused, now) =>
            paused.traverse_(p =>
              logger.info(
                s"modem.voice-resumed paused_ms=${(now - p.since).toMillis} " +
                  s"dropped_bytes=${p.droppedBytes}"
              )
            )
        }
      // Instrumentation first: a subscriber reacting to a ring can then find
      // the call's span (see modem4s-otel4s's callSpan).
      case CoreOutput.Emit(event) =>
        Clock[F].realTime.flatMap(instrumentation.event(event, _)) >>
          events.publish1(event).void
      case CoreOutput.Reply(caller, res) => caller.reply.complete(res).void
      case CoreOutput.CommandFinished(caller, cmd, sentAt, endedAt, res) =>
        wallClock.flatMap(toWall =>
          caller.trace.commandFinished(
            cmd.render,
            toWall(sentAt),
            toWall(endedAt),
            res
          )
        )
      case CoreOutput.LogDebug(message, about) =>
        inContext(about)(logger.debug(message))
      case CoreOutput.LogError(message, about) =>
        inContext(about)(logger.error(message))
    }

  /** The tone's audio goes out at the rate it plays: the modem has no flow
    * control here and a few kilobytes at once would overrun its buffer. The
    * loop waits for it, so a hang-up during the tone is seen once it is over.
    */
  private def playAtSpeed(play: AtCommand.PlayDigit): F[Unit] =
    Stream
      .chunk(Chunk.array(play.audio))
      .chunkN(ModemLoop.toneWriteBytes)
      .metered(ModemLoop.toneWriteInterval)
      .flatMap(Stream.chunk)
      .through(port.write)
      .compile
      .drain >>
      framer.update(ModemFramer.leaving) >>
      write(Chunk.array(AtCommand.LeaveVoice.bytes))

  /** The core keeps monotonic time; telemetry wants wall-clock time. */
  private val wallClock: F[FiniteDuration => FiniteDuration] =
    (Clock[F].realTime, Clock[F].monotonic).mapN((wall, mono) =>
      t => wall - (mono - t)
    )

  private def inContext(about: Option[Reply])(log: F[Unit]): F[Unit] =
    about.fold(log)(_.trace.within(log))

  private def write(bytes: Chunk[Byte]): F[Unit] =
    Stream.chunk(bytes).through(port.write).compile.drain

  private def unrouted(bytes: Chunk[Byte]): String = {
    val shown = escape(bytes.take(unroutedShown))
    val more  = if bytes.size > unroutedShown then "…" else ""
    s"modem.read-unrouted size=${bytes.size} bytes=$shown$more"
  }

  /** Printable form of raw modem bytes for logs, e.g. `OK\r\n` or `\x10R`. */
  private def escape(bytes: Chunk[Byte]): String =
    bytes.toArray.map {
      case '\r'                    => "\\r"
      case '\n'                    => "\\n"
      case b if b >= 32 && b < 127 => b.toChar.toString
      case b                       => f"\\x${b & 0xff}%02x"
    }.mkString
}

private[modem4s] object ModemLoop {

  /** A voice session paused since `since` (monotonic), and the outgoing audio
    * bytes dropped meanwhile.
    */
  final case class Suspension(since: FiniteDuration, droppedBytes: Long)

  /** Who submitted a request: where to reply, and their trace context. */
  final case class Caller[F[_]](
      reply: Deferred[F, Either[ModemError, Unit]],
      trace: CallerTrace[F]
  )

  /** Bytes shown per unrouted voice-data chunk in the debug log. */
  private val unroutedShown: Int = 64

  /** Received-audio chunks buffered per voice session. */
  val audioSinkCapacity: Int = 256

  /** A DTMF tone is written in steps of 20 ms of 8-bit audio at 8 kHz. */
  private val toneWriteBytes: Int               = 160
  private val toneWriteInterval: FiniteDuration = 20.millis

  /** Resolution of command and ring timeouts. */
  private val tickInterval: FiniteDuration = 200.millis
}
