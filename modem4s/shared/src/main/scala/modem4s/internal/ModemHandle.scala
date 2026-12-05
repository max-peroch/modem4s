package modem4s.internal

import cats.effect.*
import cats.effect.std.{Queue, Semaphore}
import cats.effect.syntax.all.*
import cats.syntax.all.*
import fs2.concurrent.{Channel, Signal, Topic}
import fs2.{Chunk, Pipe, Stream}
import modem4s.{
  ModemError,
  ModemTransport,
  Operation,
  ModemEvent,
  ModemInstrumentation,
  ModemState,
  VoiceModem
}
import modem4s.config.ModemConfig
import modem4s.model.{DtmfDigit, Frequency, PhoneNumber, ToneDuration}
import org.typelevel.log4cats.{Logger, LoggerFactory}
import scala.concurrent.duration.*

/** The public [[VoiceModem]] API over a running [[ModemLoop]].
  *
  * Every operation is a request sent into the loop's input channel; the reply
  * arrives when the pure core decides the request is done. `state` is the
  * loop's own output held as a `Signal`, not a separately maintained value.
  */
private[modem4s] final class ModemHandle[F[_]: Async] private (
    cfg: ModemConfig,
    port: ModemTransport[F],
    requests: Channel[F, (Request, ModemLoop.Caller[F])],
    stateSignal: Signal[F, ModemState],
    eventTopic: Topic[F, ModemEvent],
    audioSink: Ref[F, Option[Queue[F, Option[Chunk[Byte]]]]],
    suspended: Ref[F, Option[ModemLoop.Suspension]],
    loopFailed: Deferred[F, ModemError],
    audioGate: Semaphore[F],
    instrumentation: ModemInstrumentation[F],
    logger: Logger[F]
) extends VoiceModem[F] {

  // ── Public API ───────────────────────────────────────────────────────────

  def state: F[ModemState] = stateSignal.get

  /** Unbounded, so a slow subscriber can never stall the loop that publishes
    * (events are a few per second at most). Fails with the loop's error if the
    * loop dies — e.g. the modem was unplugged — or with [[ModemError.Closed]]
    * once the modem is released, so a subscriber waiting for a ring learns the
    * modem is gone instead of waiting forever.
    */
  def events: Stream[F, ModemEvent] =
    eventTopic.subscribeUnbounded.interruptWhen(
      loopFailed.get.map(e => Left[Throwable, Unit](e))
    )

  def answer(): F[Unit] = submit(Request.Answer)

  def hangup(): F[Unit] = submit(Request.Hangup)

  def dial(number: PhoneNumber): F[Unit] = submit(Request.Dial(number))

  // A tone is a command sequence on the port: half-duplex audio must not
  // write into it, so the audio waits for the gate.
  def sendDtmf(digit: DtmfDigit): F[Unit] =
    audioGate.permit.surround(submit(Request.Dtmf(digit)))

  def sendTone(
      freq1: Frequency,
      freq2: Option[Frequency],
      duration: ToneDuration
  ): F[Unit] =
    submit(
      Request.Send(
        AtCommand.SendToneFreq(freq1, freq2, duration),
        Operation.SendTone
      )
    )

  def receiveAudio(): Resource[F, Stream[F, Byte]] =
    voiceSession(VoiceSession.Receive)

  // The transmitter is acquired after the session, so it is released first:
  // its writer stops before the session's DLE ETX and hangup are written.
  def transmitAudio(): Resource[F, Pipe[F, Byte, Unit]] =
    voiceSession(VoiceSession.Transmit) >> transmitter

  def duplexAudio(): Resource[F, (Stream[F, Byte], Pipe[F, Byte, Unit])] =
    (voiceSession(VoiceSession.Duplex), transmitter).tupled

  /** The session starts in receive; the turns are taken by a background loop
    * that stops before the session ends, which hangs up from whichever
    * direction the modem is in.
    */
  def halfDuplexAudio(): Resource[F, (Stream[F, Byte], Pipe[F, Byte, Unit])] =
    for {
      _ <- Resource.eval(
        Async[F]
          .raiseError[Unit](ModemError.UnsupportedAudio(cfg.sampling))
          .unlessA(SpeechLevel.supports(cfg.sampling))
      )
      rx    <- voiceSession(VoiceSession.Receive)
      inbox <- Resource.eval(
        Queue.circularBuffer[F, Chunk[Byte]](ModemHandle.inboxCapacity)
      )
      _ <- takeTurns(inbox).background
    } yield (
      rx,
      (audioIn: Stream[F, Byte]) =>
        audioIn.chunks.foreach(chunk =>
          inbox.offer(chunk) >> instrumentation.audioSent(chunk.size)
        )
    )

  /** Reads the audio to send, one chunk at a time, and turns: `held` is the
    * speech heard since the quiet before it, which is sent first when the turn
    * is taken. A turn change is not cancelled halfway, so the modem is never
    * left between two directions.
    */
  private def takeTurns(inbox: Queue[F, Chunk[Byte]]): F[Unit] = {
    import TurnMachine.{Frame, Phase, Turn}
    val settings = cfg.turnTaking
    val method   = cfg.sampling

    def next(phase: Phase): F[Option[Chunk[Byte]]] =
      phase match {
        case Phase.Talking(_) =>
          Async[F].timeoutTo(
            inbox.take.map(Some(_)),
            ModemHandle.idleCheck,
            Async[F].pure(None)
          )
        case Phase.Listening(_) => inbox.take.map(Some(_))
      }

    def level(chunk: Option[Chunk[Byte]]): Double =
      chunk.fold(Double.NegativeInfinity)(SpeechLevel.rmsDbfs(_, method))

    def frame(chunk: Option[Chunk[Byte]], dbfs: Double): Frame =
      chunk.fold(Frame(loud = false, ModemHandle.idleCheck))(c =>
        Frame(
          dbfs >= settings.threshold.value,
          SpeechLevel.duration(c.size, method)
        )
      )

    // The level at each change, to tune the threshold from a real call.
    def logTurn(go: Turn, dbfs: Double): F[Unit] =
      logger.info(
        f"modem.turn to=${go.toString.toLowerCase} level_dbfs=$dbfs%.1f " +
          f"threshold_dbfs=${settings.threshold.value}%.1f"
      )

    def turn(request: Request): F[Unit] =
      Async[F].uncancelable(_ => submit(request))

    def loop(phase: Phase, held: Chunk[Byte]): F[Unit] =
      next(phase).flatMap { chunk =>
        val audio       = chunk.getOrElse(Chunk.empty[Byte])
        val dbfs        = level(chunk)
        val current     = frame(chunk, dbfs)
        val (after, go) = TurnMachine.step(settings, phase, current)
        val heard       =
          phase match {
            case Phase.Listening(_) if current.loud => held ++ audio
            case _                                  => Chunk.empty[Byte]
          }
        val act: F[Unit] = (go, after) match {
          case (Some(Turn.Talk), _) =>
            logTurn(Turn.Talk, dbfs) >> turn(Request.Talk) >> send(heard)
          case (Some(Turn.Listen), _) =>
            logTurn(Turn.Listen, dbfs) >> turn(Request.Listen)
          case (None, Phase.Talking(_))   => send(audio)
          case (None, Phase.Listening(_)) => Async[F].unit
        }
        val kept = after match {
          case Phase.Listening(_) => heard
          case Phase.Talking(_)   => Chunk.empty[Byte]
        }
        act >> loop(after, kept)
      }

    // The far end hanging up while we are still being fed audio is ordinary: the
    // modem is idle and the next turn is refused, so turns just stop. Only a
    // failure of the link ends the modem.
    loop(TurnMachine.start, Chunk.empty).handleErrorWith {
      case ModemError.IllegalTransition(_, _) =>
        logger.info("modem.turns-stopped reason=not-in-a-voice-session")
      case e =>
        loopFailed.complete(ModemHandle.asModemError(e)).void
    }
  }

  /** Audio to the far end, escaped for the voice stream, one writer at a time
    * and never while a tone is being sent. Only while the modem is
    * transmitting: after the far end hangs up the modem would read the audio as
    * commands.
    */
  private def send(audio: Chunk[Byte]): F[Unit] =
    if audio.isEmpty then Async[F].unit
    else
      audioGate.permit.surround(
        stateSignal.get.flatMap(state =>
          Stream
            .chunk(audio)
            .through(DleCodec.encodeAudio)
            .through(port.write)
            .compile
            .drain
            .whenA(state == ModemState.VoiceTransmitting)
        )
      )

  // ── Requests ─────────────────────────────────────────────────────────────

  /** Fails instead of waiting forever if the loop has died. The caller's trace
    * context is captured here, in their fiber, and travels with the request.
    */
  private def submit(req: Request): F[Unit] =
    (Deferred[F, Either[ModemError, Unit]], instrumentation.caller).flatMapN {
      (reply, trace) =>
        requests.send((req, ModemLoop.Caller(reply, trace))).flatMap {
          case Left(_)  => Async[F].raiseError(ModemError.Closed)
          case Right(_) =>
            Async[F].race(loopFailed.get, reply.get.rethrow).flatMap {
              case Left(e)  => Async[F].raiseError(e)
              case Right(_) => Async[F].unit
            }
        }
    }

  // ── Voice sessions ───────────────────────────────────────────────────────

  /** The sink is registered before the session starts so no audio after the
    * modem's CONNECT is lost, and released before it ends.
    *
    * It is a circular buffer: live audio nobody is reading yet (e.g. before
    * anyone picks up) drops its oldest chunks instead of blocking the reader,
    * which also carries hangup, DTMF and command responses.
    *
    * There is one sink slot: a session claims it only if it is free, and only
    * ever releases its own, so a rejected second session can't cut off the
    * active one's audio.
    */
  private def voiceSession(
      session: VoiceSession
  ): Resource[F, Stream[F, Byte]] =
    Resource
      .make {
        for {
          sink <- Queue.circularBuffer[F, Option[Chunk[Byte]]](
            ModemLoop.audioSinkCapacity
          )
          _ <- claim(sink).whenA(session.receives)
          _ <- submit(Request.StartVoice(session)).onError { case _ =>
            release(sink)
          }
        } yield sink
      }(sink => release(sink) >> submit(Request.EndVoice(session)))
      .map(Stream.fromQueueNoneTerminated(_).unchunks)

  private def claim(sink: Queue[F, Option[Chunk[Byte]]]): F[Unit] =
    audioSink
      .modify {
        case None  => (Some(sink), true)
        case taken => (taken, false)
      }
      .flatMap(claimed =>
        Async[F].raiseError(ModemError.AudioSessionBusy).unlessA(claimed)
      )

  private def release(sink: Queue[F, Option[Chunk[Byte]]]): F[Unit] =
    audioSink.update(_.filterNot(_ eq sink))

  /** A single writer per session owns the port's transmit side, so any number
    * of users can transmit without interleaving bytes on the wire.
    *
    * While the session is suspended the modem reads commands, so audio is
    * dropped rather than queued: it would only arrive late once the session
    * resumes. A chunk already past the check may still follow DLE ETX; the
    * modem should skip it while looking for the next command's AT prefix
    * (untested on the USR5637).
    */
  private def transmitter: Resource[F, Pipe[F, Byte, Unit]] =
    for {
      outgoing <- Resource.eval(Channel.bounded[F, Chunk[Byte]](64))
      _        <- outgoing.stream
        .evalFilterNot(chunk =>
          suspended.modify {
            case Some(p) =>
              (Some(p.copy(droppedBytes = p.droppedBytes + chunk.size)), true)
            case None => (None, false)
          }
        )
        .unchunks
        .through(DleCodec.encodeAudio)
        .through(port.write)
        .compile
        .drain
        // A write failure means the port is gone: fail the whole modem, as a
        // read-side disconnect would, and let senders see the channel close.
        .onError { case e =>
          loopFailed.complete(ModemHandle.asModemError(e)).void
        }
        .guarantee(outgoing.close.void)
        .background
    } yield (audioIn: Stream[F, Byte]) =>
      audioIn.chunks.foreach(chunk =>
        outgoing.send(chunk).flatMap {
          case Left(_)  => Async[F].raiseError(ModemError.Closed)
          case Right(_) => instrumentation.audioSent(chunk.size)
        }
      )
}

private[modem4s] object ModemHandle {

  /** Audio chunks waiting to be sent: a chunk is 20 ms of speech, so this holds
    * about a second and a half while the modem is switching.
    */
  private val inboxCapacity: Int = 64

  /** How long a talking turn waits for audio before counting the quiet. */
  private val idleCheck: FiniteDuration = 100.millis

  /** Whatever ended the loop, as the domain error callers see: failures of the
    * link are already [[ModemError.PortFailed]] (see [[reportingFailures]]), so
    * anything else is a defect.
    */
  private[internal] def asModemError(e: Throwable): ModemError =
    e match {
      case m: ModemError => m
      case other         => ModemError.Unexpected(other)
    }

  /** The link as the modem sees it: any failure of `port` itself, whatever the
    * transport, means the modem is gone ([[ModemError.PortFailed]]) — decided
    * by where the error comes from, not by its type.
    */
  private def reportingFailures[F[_]: Async](
      port: ModemTransport[F]
  ): ModemTransport[F] =
    new ModemTransport[F] {
      val read: Stream[F, Byte]      = port.read.adaptError(portFailed)
      val write: Pipe[F, Byte, Unit] = in =>
        port.write(in).adaptError(portFailed)
    }

  private val portFailed: PartialFunction[Throwable, Throwable] = {
    case e: ModemError => e
    case e             => ModemError.PortFailed(e)
  }

  /** Runs the modem over `transport`, which the caller owns: it is not closed
    * here.
    */
  def resource[F[_]: Async: LoggerFactory](
      transport: ModemTransport[F],
      cfg: ModemConfig,
      userInstrumentation: ModemInstrumentation[F]
  ): Resource[F, ModemHandle[F]] = {
    val port   = reportingFailures(transport)
    val logger = LoggerFactory[F].getLoggerFromClass(classOf[ModemHandle[F]])
    val instrumentation =
      new GuardedInstrumentation(userInstrumentation, logger)
    for {
      // Closed on release, after the loop has stopped: a request made later
      // fails with ModemError.Closed instead of waiting for a reply.
      requests <- Resource.make(
        Channel.unbounded[F, (Request, ModemLoop.Caller[F])]
      )(_.close.void)
      events <- Resource.eval(Topic[F, ModemEvent])
      sink   <- Resource.eval(
        Ref.of[F, Option[Queue[F, Option[Chunk[Byte]]]]](None)
      )
      suspended <- Resource.eval(
        Ref.of[F, Option[ModemLoop.Suspension]](None)
      )
      framer <- Resource.eval(
        Ref.of[F, ModemFramer.State](ModemFramer.State.initial)
      )
      droppedAudio <- Resource.eval(Ref.of[F, Long](0L))
      // Completed with Closed on release (a no-op if the loop already
      // failed), so callers still waiting for a reply are woken up.
      failed <- Resource.make(Deferred[F, ModemError])(
        _.complete(ModemError.Closed).void
      )
      loop = new ModemLoop(
        port,
        cfg,
        requests,
        events,
        sink,
        suspended,
        instrumentation,
        framer,
        droppedAudio
      )
      state <- loop.states
        .handleErrorWith { e =>
          val error = asModemError(e)
          Stream.exec(
            logger.error(s"modem.loop-failed error=${error.getMessage}") >>
              instrumentation.failed(error) >>
              failed.complete(error).void
          ) ++ Stream.emit(ModemState.Failed(error))
        }
        .holdResource(ModemState.Idle)
      gate <- Resource.eval(Semaphore[F](1))
      handle = new ModemHandle(
        cfg,
        port,
        requests,
        state,
        events,
        sink,
        suspended,
        failed,
        gate,
        instrumentation,
        logger
      )
      // Released before the loop stops, so the hangup can still be sent.
      _ <- Resource.onFinalize(hangUpOnRelease(handle, logger))
      _ <- Resource.eval(initialize(handle, cfg, instrumentation, logger))
    } yield handle
  }

  /** Puts the line back on-hook when the modem is released mid-call (answered
    * or dialled, with no session left to hang up): a modem left at `AT+VLS=1`
    * holds the line until its next `ATZ`, and the far end hears busy. Idle and
    * ringing are on-hook already, and a failed modem cannot be reached. A
    * failed hangup is logged, not raised: release must still close the port.
    */
  private def hangUpOnRelease[F[_]: Async](
      h: ModemHandle[F],
      logger: Logger[F]
  ): F[Unit] =
    h.state.flatMap {
      case ModemState.Idle | ModemState.Ringing | ModemState.Failed(_) =>
        Async[F].unit
      case state =>
        logger.info(s"modem.release-hangup state=$state") >>
          h.hangup()
            .handleErrorWith(e =>
              logger.warn(s"modem.release-hangup-failed error=${e.getMessage}")
            )
    }

  private def initialize[F[_]: Async](
      h: ModemHandle[F],
      cfg: ModemConfig,
      instrumentation: ModemInstrumentation[F],
      logger: Logger[F]
  ): F[Unit] = {
    import AtCommand.*
    val g = cfg.gains
    // No +VLS here: the line stays on-hook (+VLS=0 after ATZ) so incoming
    // calls can ring; the line is selected in answer().
    val steps: List[AtCommand] =
      cfg.flowControl.map(SetFlowControl.apply).toList ++ List(
        SetSamplingMethod(cfg.sampling),
        SetTransmitGain(g.transmit),
        SetReceiveGain(g.receive),
        SetMicGain(g.microphone),
        SetSpeakerGain(g.speaker),
        SetCallerIdMode(cfg.callerIdMode),
        SetInactivityTimer(cfg.inactivityTime)
      ) ++ cfg.eventMask.map(SetEventMask.apply).toList
        ++ cfg.silenceDetect.map { sd =>
          SetSilenceDetection(sd.sensitivity, sd.hangoverTime)
        }.toList

    def run(cmd: AtCommand): F[Unit] =
      h.submit(Request.Send(cmd, Operation.Initialize)).adaptError {
        case e: ModemError =>
          ModemError.InitializationFailed(cmd.render, e)
      }

    // The modem acks both ATZ and AT+FCLASS=8 with OK before the underlying
    // reset / DSP voice-mode switch has actually settled; a command sent
    // immediately after either can still get ERROR'd.
    instrumentation.initializing(
      run(Reset) >> Async[F].sleep(500.millis) >>
        run(VoiceMode) >> Async[F].sleep(500.millis) >>
        steps.traverse_(run)
    ) <* logger.info("modem.initialized")
  }
}
