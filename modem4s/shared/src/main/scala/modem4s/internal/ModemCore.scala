package modem4s.internal

import cats.data.{Chain, NonEmptyList, ReaderWriterState}
import cats.syntax.all.*
import modem4s.{FailureCode, ModemError, ModemEvent, ModemState, Operation}
import modem4s.config.{ModemConfig, VoiceSamplingMethod}
import modem4s.model.DtmfDigit

import scala.concurrent.duration.*

/** The modem's behaviour as a pure `ReaderWriterState` program.
  *
  *   - Reader: [[ModemCore.Env]] — the config and the current time
  *   - Writer: the [[CoreOutput]]s to carry out, in order
  *   - State: the [[CoreModel]]
  *
  * Wraps [[ModemFsm]] (call-state transitions) and adds the single command in
  * flight and which responses finish it, requests queued behind it, guards on
  * requests, and command and ring timeouts driven by [[CoreInput.Tick]]. Voice
  * audio never passes through here.
  */
private[modem4s] object ModemCore {

  final case class Env(cfg: ModemConfig, now: FiniteDuration)

  type Core[R, A] =
    ReaderWriterState[Env, Chain[CoreOutput[R]], CoreModel[R], A]

  /** The program for one input. */
  def program[R](input: CoreInput[R]): Core[R, Unit] =
    new Machine[R].program(input)

  /** Run one input: the next model and the outputs, in order. */
  def step[R](
      cfg: ModemConfig,
      model: CoreModel[R],
      now: FiniteDuration,
      input: CoreInput[R]
  ): (CoreModel[R], List[CoreOutput[R]]) = {
    val (out, next, _) = program(input).run(Env(cfg, now), model).value
    (next, out.toList)
  }

  /** Fixes the reply type once so the programs below read without type
    * annotations.
    */
  private final class Machine[R] {
    private type P[A] = Core[R, A]
    private val RWS = ReaderWriterState

    private val unit: P[Unit]                                    = RWS.pure(())
    private val env: P[Env]                                      = RWS.ask
    private val model: P[CoreModel[R]]                           = RWS.get
    private def modify(f: CoreModel[R] => CoreModel[R]): P[Unit] =
      RWS.modify(f)
    private def tell(outputs: CoreOutput[R]*): P[Unit] =
      RWS.tell(Chain.fromSeq(outputs))
    private def debug(message: String, about: Option[R] = None): P[Unit] =
      tell(CoreOutput.LogDebug(message, about))

    def program(input: CoreInput[R]): P[Unit] =
      input match {
        case CoreInput.Line(text, r) => onLine(text, r)
        case CoreInput.Dle(ev)       =>
          debug(s"modem.dle-event event=$ev") >>
            fsm(FsmInput.DleEventReceived(ev))
        case CoreInput.Submit(req, r) =>
          modify(m => m.copy(waiting = m.waiting.enqueue((req, r)))) >> drain
        case CoreInput.Tick => onTick
      }

    // ── Responses ──────────────────────────────────────────────────────────

    private def onLine(text: String, r: AtResponse): P[Unit] =
      model.flatMap(m =>
        debug(s"modem.response line=$text", m.pending.map(_.replyTo))
      ) >>
        fsm(FsmInput.ResponseReceived(r)) >>
        model.flatMap(_.pending.fold(unit)(settle(_, r)))

    /** Decide whether `r` finishes the pending command. */
    private def settle(p: CoreModel.Pending[R], r: AtResponse): P[Unit] =
      r match {
        case AtResponse.Ok | AtResponse.Connect | AtResponse.VoiceData =>
          modify(_.copy(pending = None)) >>
            fsm(FsmInput.CommandIssued(p.cmd)) >>
            finished(p, Right(())) >>
            tell(CoreOutput.ResumeAudio).whenA(startsVoice(p.cmd)) >>
            (p.andThen match {
              case next :: rest => issue(next, p.replyTo, rest)
              case Nil          => tell(CoreOutput.Reply(p.replyTo, Right(())))
            }) >>
            drain
        case AtResponse.Error     => failProtocol(p, FailureCode.Error)
        case AtResponse.Busy      => failProtocol(p, FailureCode.Busy)
        case AtResponse.NoCarrier => failProtocol(p, FailureCode.NoCarrier)
        case AtResponse.NoAnswer  => failProtocol(p, FailureCode.NoAnswer)
        case other                => // intermediate (echo, RING, +VCID, …)
          debug(
            s"modem.response-not-terminal cmd=${p.cmd.render} response=$other",
            Some(p.replyTo)
          )
      }

    private def failProtocol(
        p: CoreModel.Pending[R],
        code: FailureCode
    ): P[Unit] =
      fail(p, ModemError.ProtocolError(p.cmd.render, code))

    private def fail(p: CoreModel.Pending[R], err: ModemError): P[Unit] =
      modify(_.copy(pending = None)) >>
        // A tone that failed mid-way left the modem in an unknown transmit
        // state: treat it as left, so ending the session hangs up.
        (p.cmd match {
          case AtCommand.PlayDigit(_, _) =>
            fsm(FsmInput.CommandIssued(AtCommand.LeaveVoice))
          case _ => unit
        }) >>
        finished(p, Left(err)) >>
        tell(
          CoreOutput.LogError(
            s"modem.command-failed cmd=${p.cmd.render} error=${err.getMessage}",
            Some(p.replyTo)
          ),
          CoreOutput.Reply(p.replyTo, Left(err))
        ) >>
        drain

    private def finished(
        p: CoreModel.Pending[R],
        result: Either[ModemError, Unit]
    ): P[Unit] =
      env.flatMap(e =>
        tell(
          CoreOutput.CommandFinished(p.replyTo, p.cmd, p.sentAt, e.now, result)
        )
      )

    // ── Time ───────────────────────────────────────────────────────────────

    private val onTick: P[Unit] =
      for {
        e <- env
        m <- model
        _ <- m.pending
          .filter(p => e.now >= p.deadline)
          .fold(unit)(p => fail(p, ModemError.CommandTimeout(p.cmd.render)))
        after <- model
        // A missed or abandoned call must not leave the FSM stuck in Ringing.
        stale = after.state == ModemState.Ringing &&
          e.now - after.lastRing > e.cfg.ringTimeout.value
        _ <- (debug("modem.ringing-timed-out") >>
          fsm(FsmInput.RingingTimedOut)).whenA(stale)
      } yield ()

    // ── Requests ───────────────────────────────────────────────────────────

    /** Write `cmd` and wait for its final response. */
    private def issue(
        cmd: AtCommand,
        r: R,
        andThen: List[AtCommand] = Nil
    ): P[Unit] =
      env.flatMap(e =>
        modify(
          _.copy(pending =
            Some(
              CoreModel.Pending(
                cmd,
                r,
                sentAt = e.now,
                deadline = e.now + e.cfg.commandTimeout.value + playTime(cmd),
                andThen = andThen
              )
            )
          )
        ) >> tell(
          CoreOutput.LogDebug(s"modem.write cmd=${cmd.render}", Some(r)),
          CoreOutput.Write(cmd)
        )
      )

    /** Execute waiting requests until one leaves a command in flight. */
    private def drain: P[Unit] =
      model.flatMap { m =>
        if m.pending.isDefined then unit
        else
          m.waiting.dequeueOption.fold(unit) { case ((req, r), rest) =>
            modify(_.copy(waiting = rest)) >> execute(req, r) >> drain
          }
      }

    private def execute(req: Request, r: R): P[Unit] =
      (env, model).tupled.flatMap { (e, m) =>
        def done(effects: CoreOutput[R]*): P[Unit] =
          tell(effects :+ CoreOutput.Reply(r, Right(()))*)
        def illegal(operation: Operation): P[Unit] =
          tell(
            CoreOutput.Reply(
              r,
              Left(ModemError.IllegalTransition(m.state, operation))
            )
          )
        // In voice data the modem reads AT commands as audio: leave it first,
        // and only send `cmd` once the modem is back in command mode.
        def leaveVoiceThen(cmd: AtCommand): P[Unit] =
          issue(leaving(m.state), r, andThen = List(cmd))

        req match {
          // Voice-mode answer is +VLS with the line selected, not ATA: the
          // USR modem echoes a voice-mode ATA and then never responds.
          case Request.Answer =>
            if m.state == ModemState.Ringing then
              issue(AtCommand.SetLineSelect(e.cfg.answerLine), r)
            else illegal(Operation.Answer)

          case Request.Hangup =>
            if isVoice(m.state) then leaveVoiceThen(AtCommand.Hangup)
            else issue(AtCommand.Hangup, r)

          case Request.Dial(number) =>
            if m.state == ModemState.Idle then issue(AtCommand.Dial(number), r)
            else illegal(Operation.Dial)

          case Request.Send(cmd, operation) =>
            if isVoice(m.state) then illegal(operation) else issue(cmd, r)

          case Request.StartVoice(session) =>
            if m.state == ModemState.OffHook then issue(session.command, r)
            else illegal(session.operation)

          // Any voice state is the session's own: there is only one session
          // at a time, and a request to end one is only made after it started,
          // so a half-duplex session ends from either direction. Off-hook
          // here means the session was left mid-way (e.g. a DTMF whose resume
          // failed): hang up anyway, or the line stays busy.
          case Request.EndVoice(_) =>
            if isVoice(m.state) then leaveVoiceThen(AtCommand.Hangup)
            else if m.state == ModemState.OffHook then
              issue(AtCommand.Hangup, r)
            else done()

          // Half-duplex audio changes direction within its session: the
          // session's audio stays open across the change, which the pause
          // announces, and is resumed by the receive restart.
          case Request.Talk =>
            if m.state == ModemState.VoiceReceiving then
              tell(CoreOutput.SuspendAudio) >>
                issue(
                  AtCommand.LeaveReceive,
                  r,
                  andThen = List(AtCommand.TransmitTurn)
                )
            else illegal(Operation.TransmitAudio)

          case Request.Listen =>
            if m.state == ModemState.VoiceTransmitting then
              tell(CoreOutput.SuspendAudio) >>
                issue(
                  AtCommand.LeaveVoice,
                  r,
                  andThen = List(AtCommand.VoiceReceive)
                )
            else illegal(Operation.ReceiveAudio)

          // Neither DLE <digit> in voice data (V.253 defines it only
          // modem→host) nor +VTS reached a door intercom on the USR modem: the digit
          // goes out as 8-bit audio in a transmit session of its own. A voice
          // session is paused for it and resumed.
          // The pause is announced first, so the shell keeps the session's
          // audio stream open over the modem's end of voice data.
          case Request.Dtmf(digit) =>
            val tone = toneSteps(digit, e.cfg)
            VoiceSession.values.find(_.state == m.state) match {
              case Some(session) =>
                tell(CoreOutput.SuspendAudio) >>
                  issue(
                    leaving(m.state),
                    r,
                    andThen = tone.append(session.command).toList
                  )
              case None => issue(tone.head, r, tone.tail)
            }
        }
      }

    // ── FSM ────────────────────────────────────────────────────────────────

    /** Run an FSM transition on the model's state and record its events. */
    private def fsm(in: FsmInput): P[Unit] =
      for {
        e <- env
        m <- model
        (state, events) = ModemFsm.transition(in).run(m.state).value
        rang            = events.contains(ModemEvent.RingDetected)
        _ <- modify(
          _.copy(state = state, lastRing = if rang then e.now else m.lastRing)
        )
        _ <- tell(events.flatMap {
          case changed @ ModemEvent.StateChanged(from, to) =>
            List(
              CoreOutput.LogDebug(show"modem.state-changed from=$from to=$to"),
              CoreOutput.Emit(changed)
            )
          case event => List(CoreOutput.Emit(event))
        }*)
      } yield ()
  }

  /** The commands that send `digit` as audio and restore the sampling method:
    * 8-bit linear is the format a door intercom recognised on the USR5637.
    */
  private def toneSteps(
      digit: DtmfDigit,
      cfg: ModemConfig
  ): NonEmptyList[AtCommand] = {
    val tone     = VoiceSamplingMethod.Linear8Bit8kHz
    val reformat = cfg.sampling != tone
    def sampling(vsm: VoiceSamplingMethod): List[AtCommand] =
      if reformat then List(AtCommand.SetSamplingMethod(vsm)) else Nil
    NonEmptyList(
      AtCommand.TransmitTurn,
      List(AtCommand.PlayDigit(digit, cfg.dtmfDuration))
    ).prependList(sampling(tone)) ++ sampling(cfg.sampling)
  }

  /** A tone is written as it plays, so its command is not answered before then.
    */
  private def playTime(cmd: AtCommand): FiniteDuration =
    cmd match {
      case play: AtCommand.PlayDigit => play.playTime
      case _                         => Duration.Zero
    }

  /** How to leave the voice data the modem is in: each direction ends its own
    * way (see [[AtCommand.LeaveReceive]]).
    */
  private def leaving(state: ModemState): AtCommand =
    state match {
      case ModemState.VoiceReceiving => AtCommand.LeaveReceive
      case _                         => AtCommand.LeaveVoice
    }

  private def startsVoice(cmd: AtCommand): Boolean =
    VoiceSession.values.exists(_.command == cmd)

  private def isVoice(state: ModemState): Boolean =
    state match {
      case ModemState.VoiceReceiving | ModemState.VoiceTransmitting |
          ModemState.VoiceDuplex =>
        true
      case _ => false
    }
}
