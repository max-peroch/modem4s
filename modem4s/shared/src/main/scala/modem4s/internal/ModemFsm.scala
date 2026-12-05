package modem4s.internal

import cats.data.State
import modem4s.{CallFailure, ModemEvent, ModemState}
import modem4s.ModemState.*
import modem4s.ModemEvent.*

/** Call-state transitions as `State[ModemState, List[ModemEvent]]` programs:
  * each input yields a transition that moves the state and says which events
  * that move produced.
  */
private[modem4s] object ModemFsm {

  type Transition = State[ModemState, List[ModemEvent]]

  def transition(input: FsmInput): Transition =
    input match {
      case FsmInput.ResponseReceived(r) => State.get.flatMap(onResponse(_, r))
      case FsmInput.DleEventReceived(e) => State.get.flatMap(onDleEvent(_, e))
      case FsmInput.CommandIssued(cmd)  => State.get.flatMap(onCommand(_, cmd))
      case FsmInput.RingingTimedOut     =>
        State.get.flatMap(s => if s == Ringing then goto(Idle) else stay)
    }

  // ── Combinators ──────────────────────────────────────────────────────────

  /** Move to `to`, emitting StateChanged only if that is a change. */
  private def goto(to: ModemState, extra: ModemEvent*): Transition =
    State { from =>
      val changed = if from != to then List(StateChanged(from, to)) else Nil
      (to, changed ++ extra)
    }

  private def emit(events: ModemEvent*): Transition = State.pure(events.toList)

  private val stay: Transition = State.pure(Nil)

  // ── Transitions ──────────────────────────────────────────────────────────

  private def onResponse(state: ModemState, r: AtResponse): Transition =
    (state, r) match {
      case (_, AtResponse.Ring)               => goto(Ringing, RingDetected)
      case (_, AtResponse.CallerIdLine(info)) => emit(CallerIdReceived(info))

      case (Dialing(_), AtResponse.Connect) => goto(OffHook, CallConnected)
      case (Dialing(_), AtResponse.Busy)    =>
        goto(Idle, BusyDetected, CallFailed(CallFailure.Busy))
      case (Dialing(_), AtResponse.NoCarrier) =>
        goto(Idle, CallFailed(CallFailure.NoCarrier))
      case (Dialing(_), AtResponse.NoAnswer) =>
        goto(Idle, CallFailed(CallFailure.NoAnswer))

      case (Ringing, AtResponse.Connect | AtResponse.VoiceData) =>
        goto(OffHook, CallConnected)

      case (
            Ringing | OffHook | VoiceReceiving | VoiceTransmitting |
            VoiceDuplex,
            AtResponse.NoCarrier
          ) =>
        goto(Idle, RemoteHangup)

      case _ => stay
    }

  private def onDleEvent(state: ModemState, e: DleEvent): Transition =
    e match {
      case DleEvent.DtmfTone(digit)   => emit(DtmfReceived(digit))
      case DleEvent.AnswerTone        => emit(AnswerToneDetected)
      case DleEvent.BusyTone          => emit(BusyDetected)
      case DleEvent.DataCallingTone   => emit(DataCallingToneDetected)
      case DleEvent.FaxCallingTone    => emit(FaxCallingToneDetected)
      case DleEvent.SilenceDetected   => emit(ModemEvent.SilenceDetected)
      case DleEvent.OnHook            => goto(Idle, RemoteHangup)
      case DleEvent.OffHook           => goto(OffHook)
      case DleEvent.RingDetected      => goto(Ringing, ModemEvent.RingDetected)
      case DleEvent.EndOfTransmission =>
        state match {
          case VoiceReceiving | VoiceTransmitting | VoiceDuplex => goto(OffHook)
          case _                                                => stay
        }
    }

  private def onCommand(state: ModemState, cmd: AtCommand): Transition =
    cmd match {
      case AtCommand.Dial(number) => goto(Dialing(number))

      // In voice mode, selecting the telephone line is how the call is
      // answered (the USR modem never acks a voice-mode ATA).
      case AtCommand.SetLineSelect(_) => goto(OffHook)

      // The modem's OK to DLE ETX or DLE !: it is back in command mode.
      case AtCommand.LeaveVoice | AtCommand.LeaveReceive =>
        state match {
          case VoiceReceiving | VoiceTransmitting | VoiceDuplex => goto(OffHook)
          case _                                                => stay
        }

      // A DTMF tone's transmit session starts and ends within one request.
      case AtCommand.TransmitTurn    => goto(VoiceTransmitting)
      case AtCommand.PlayDigit(_, _) =>
        state match {
          case VoiceTransmitting => goto(OffHook)
          case _                 => stay
        }

      case AtCommand.Reset         => goto(Idle)
      case AtCommand.Hangup        => if state != Idle then goto(Idle) else stay
      case AtCommand.VoiceReceive  => goto(VoiceReceiving)
      case AtCommand.VoiceTransmit => goto(VoiceTransmitting)
      case AtCommand.VoiceDuplex   => goto(VoiceDuplex)
      case _                       => stay
    }
}
