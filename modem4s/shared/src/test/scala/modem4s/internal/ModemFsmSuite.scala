package modem4s.internal

import munit.FunSuite
import modem4s.{CallFailure, ModemEvent, ModemState}
import modem4s.ModemState.*
import modem4s.ModemEvent.*
import modem4s.model.{DtmfDigit, PhoneNumber}

class ModemFsmSuite extends FunSuite {

  private def step(
      state: ModemState,
      input: FsmInput
  ): (ModemState, List[ModemEvent]) =
    ModemFsm.transition(input).run(state).value

  private val number =
    PhoneNumber.from("+15551234567").getOrElse(fail("invalid test fixture"))

  // ---- RING / caller ID -------------------------------------------------------

  test("Idle + RING response → Ringing, StateChanged") {
    val (state, events) = step(Idle, FsmInput.ResponseReceived(AtResponse.Ring))
    assertEquals(state, Ringing)
    assert(events.contains(StateChanged(Idle, Ringing)))
  }

  test("any state + CallerIdLine → emits CallerIdReceived, state unchanged") {
    val info =
      modem4s.model.CallerIdInfo(modem4s.model.CallerNumber.Withheld, None)
    val (state, events) =
      step(Ringing, FsmInput.ResponseReceived(AtResponse.CallerIdLine(info)))
    assertEquals(state, Ringing)
    assert(events.exists { case CallerIdReceived(_) => true; case _ => false })
  }

  // ---- Dialing ----------------------------------------------------------------

  test("CommandIssued(Dial) → Dialing, StateChanged") {
    val (state, events) =
      step(Idle, FsmInput.CommandIssued(AtCommand.Dial(number)))
    assertEquals(state, Dialing(number))
    assert(events.contains(StateChanged(Idle, Dialing(number))))
  }

  test("Dialing + CONNECT → OffHook, CallConnected") {
    val (state, events) =
      step(Dialing(number), FsmInput.ResponseReceived(AtResponse.Connect))
    assertEquals(state, OffHook)
    assert(events.contains(CallConnected))
    assert(events.contains(StateChanged(Dialing(number), OffHook)))
  }

  test("Dialing + BUSY → Idle, BusyDetected + CallFailed") {
    val (state, events) =
      step(Dialing(number), FsmInput.ResponseReceived(AtResponse.Busy))
    assertEquals(state, Idle)
    assert(events.contains(BusyDetected))
    assert(events.contains(CallFailed(CallFailure.Busy)))
  }

  test("Dialing + NO CARRIER → Idle, CallFailed") {
    val (state, events) =
      step(Dialing(number), FsmInput.ResponseReceived(AtResponse.NoCarrier))
    assertEquals(state, Idle)
    assert(events.contains(CallFailed(CallFailure.NoCarrier)))
  }

  test("Dialing + NO ANSWER → Idle, CallFailed") {
    val (state, events) =
      step(Dialing(number), FsmInput.ResponseReceived(AtResponse.NoAnswer))
    assertEquals(state, Idle)
    assert(events.contains(CallFailed(CallFailure.NoAnswer)))
  }

  // ---- Ringing / answer -------------------------------------------------------

  test("Ringing + CONNECT VOICE → OffHook, CallConnected") {
    val (state, events) =
      step(Ringing, FsmInput.ResponseReceived(AtResponse.VoiceData))
    assertEquals(state, OffHook)
    assert(events.contains(CallConnected))
  }

  test("Ringing + NO CARRIER → Idle, RemoteHangup") {
    val (state, events) =
      step(Ringing, FsmInput.ResponseReceived(AtResponse.NoCarrier))
    assertEquals(state, Idle)
    assert(events.contains(RemoteHangup))
  }

  test("CommandIssued(SetLineSelect(TelephoneLine)) → OffHook (voice answer)") {
    val (state, events) = step(
      Ringing,
      FsmInput.CommandIssued(
        AtCommand.SetLineSelect(modem4s.config.AnswerLine.TelephoneLine)
      )
    )
    assertEquals(state, OffHook)
    assert(events.contains(StateChanged(Ringing, OffHook)))
  }

  test("CommandIssued(Reset) → Idle") {
    val (state, events) = step(Ringing, FsmInput.CommandIssued(AtCommand.Reset))
    assertEquals(state, Idle)
    assert(events.contains(StateChanged(Ringing, Idle)))
  }

  test("RingingTimedOut: Ringing → Idle") {
    val (state, events) = step(Ringing, FsmInput.RingingTimedOut)
    assertEquals(state, Idle)
    assert(events.contains(StateChanged(Ringing, Idle)))
  }

  test("RingingTimedOut ignored outside Ringing") {
    val (state, events) = step(OffHook, FsmInput.RingingTimedOut)
    assertEquals(state, OffHook)
    assert(events.isEmpty)
  }

  test("every ring emits RingDetected, even when already Ringing") {
    val (_, fromDle) =
      step(Ringing, FsmInput.DleEventReceived(DleEvent.RingDetected))
    val (_, fromText) =
      step(Ringing, FsmInput.ResponseReceived(AtResponse.Ring))
    assertEquals(fromDle, List(RingDetected))
    assertEquals(fromText, List(RingDetected))
  }

  // ---- Voice mode transitions -------------------------------------------------

  test("CommandIssued(VoiceReceive) → VoiceReceiving") {
    val (state, _) =
      step(OffHook, FsmInput.CommandIssued(AtCommand.VoiceReceive))
    assertEquals(state, VoiceReceiving)
  }

  test("CommandIssued(VoiceTransmit) → VoiceTransmitting") {
    val (state, _) =
      step(OffHook, FsmInput.CommandIssued(AtCommand.VoiceTransmit))
    assertEquals(state, VoiceTransmitting)
  }

  test("CommandIssued(VoiceDuplex) → VoiceDuplex") {
    val (state, _) =
      step(OffHook, FsmInput.CommandIssued(AtCommand.VoiceDuplex))
    assertEquals(state, VoiceDuplex)
  }

  // ---- DLE events -------------------------------------------------------------

  test("DleEvent OnHook → Idle, RemoteHangup") {
    val (state, events) =
      step(VoiceReceiving, FsmInput.DleEventReceived(DleEvent.OnHook))
    assertEquals(state, Idle)
    assert(events.contains(RemoteHangup))
  }

  test("DleEvent DtmfTone → DtmfReceived, state unchanged") {
    val (state, events) = step(
      VoiceDuplex,
      FsmInput.DleEventReceived(DleEvent.DtmfTone(DtmfDigit.D7))
    )
    assertEquals(state, VoiceDuplex)
    assert(events.exists {
      case DtmfReceived(DtmfDigit.D7) => true; case _ => false
    })
  }

  test("DleEvent EndOfTransmission in VoiceReceiving → OffHook") {
    val (state, _) =
      step(
        VoiceReceiving,
        FsmInput.DleEventReceived(DleEvent.EndOfTransmission)
      )
    assertEquals(state, OffHook)
  }

  test("DleEvent EndOfTransmission in Idle → state unchanged") {
    val (state, events) =
      step(Idle, FsmInput.DleEventReceived(DleEvent.EndOfTransmission))
    assertEquals(state, Idle)
    assertEquals(events, Nil)
  }

  test("DleEvent SilenceDetected → SilenceDetected event, state unchanged") {
    val (state, events) =
      step(VoiceReceiving, FsmInput.DleEventReceived(DleEvent.SilenceDetected))
    assertEquals(state, VoiceReceiving)
    assert(events.contains(ModemEvent.SilenceDetected))
  }

  // ---- Hangup -----------------------------------------------------------------

  test("CommandIssued(Hangup) from non-Idle → Idle, StateChanged") {
    val (state, events) =
      step(OffHook, FsmInput.CommandIssued(AtCommand.Hangup))
    assertEquals(state, Idle)
    assert(events.contains(StateChanged(OffHook, Idle)))
  }

  test("CommandIssued(Hangup) from Idle → no change, no events") {
    val (state, events) = step(Idle, FsmInput.CommandIssued(AtCommand.Hangup))
    assertEquals(state, Idle)
    assertEquals(events, Nil)
  }

  // ---- goto no-op when state unchanged ----------------------------------------

  test("StateChanged not emitted when transitioning to same state") {
    val (state, events) =
      step(Ringing, FsmInput.ResponseReceived(AtResponse.Ring))
    assertEquals(state, Ringing)
    assert(!events.exists { case StateChanged(_, _) => true; case _ => false })
  }
}
