package modem4s.internal

import modem4s.{FailureCode, ModemError, ModemEvent, ModemState, Operation}
import modem4s.config.{AnswerLine, ModemConfig, VoiceSamplingMethod}
import modem4s.model.DtmfDigit
import munit.FunSuite

import scala.concurrent.duration.*

class ModemCoreSuite extends FunSuite {

  private val cfg = ModemConfig.default // commandTimeout 5s, ringTimeout 10s

  /** Replies are identified by plain strings in these tests. */
  private type Out = CoreOutput[String]

  private def run(
      inputs: (FiniteDuration, CoreInput[String])*
  ): (CoreModel[String], List[Out]) =
    runFrom(CoreModel.initial[String], inputs*)

  private def runFrom(
      start: CoreModel[String],
      inputs: (FiniteDuration, CoreInput[String])*
  ): (CoreModel[String], List[Out]) =
    inputs.foldLeft((start, List.empty[Out])) { case ((m, acc), (now, in)) =>
      val (next, out) = ModemCore.step(cfg, m, now, in)
      (next, acc ++ out)
    }

  private def at(s: Int): FiniteDuration = s.seconds

  private def writes(out: List[Out]): List[AtCommand] =
    out.collect { case CoreOutput.Write(cmd) => cmd }

  private def replies(
      out: List[Out]
  ): List[(String, Either[ModemError, Unit])] =
    out.collect { case CoreOutput.Reply(id, res) => (id, res) }

  private def send(cmd: AtCommand, id: String): CoreInput[String] =
    CoreInput.Submit(Request.Send(cmd, Operation.Initialize), id)

  private val ring: CoreInput[String] = CoreInput.Dle(DleEvent.RingDetected)
  private def line(text: String): CoreInput[String] =
    CoreInput.Line(text, AtResponse.parse(text))
  private val ok: CoreInput[String] = line("OK")

  // ---- command acknowledgement -----------------------------------------------

  test("OK completes the pending command") {
    val (m, out) = run(at(0) -> send(AtCommand.Reset, "a"), at(0) -> ok)
    assertEquals(writes(out), List(AtCommand.Reset))
    assertEquals(replies(out), List("a" -> Right(())))
    assertEquals(m.pending, None)
  }

  test("the modem's echo does not complete the command") {
    val (m, out) = run(
      at(0) -> send(AtCommand.Reset, "a"),
      at(0) -> line("ATZ")
    )
    assertEquals(replies(out), Nil)
    assert(m.pending.isDefined)
  }

  test("ERROR fails the pending command") {
    val (_, out) = run(
      at(0) -> send(AtCommand.VoiceMode, "a"),
      at(0) -> line("ERROR")
    )
    assertEquals(
      replies(out),
      List(
        "a" -> Left(ModemError.ProtocolError("AT+FCLASS=8", FailureCode.Error))
      )
    )
  }

  test("no response times out on the first tick past the deadline") {
    // The live-test failure: a voice-mode ATA was echoed and never answered.
    val (m, out) = run(
      at(0) -> send(AtCommand.VoiceMode, "a"),
      at(0) -> line("AT+FCLASS=8"),
      at(4) -> CoreInput.Tick,
      at(5) -> CoreInput.Tick
    )
    assertEquals(
      replies(out),
      List("a" -> Left(ModemError.CommandTimeout("AT+FCLASS=8")))
    )
    assert(out.exists {
      case CoreOutput.LogError(msg, _) => msg.contains("cmd=AT+FCLASS=8")
      case _                           => false
    })
    assertEquals(m.pending, None)
  }

  test("requests queue behind the command in flight, in order") {
    val (_, first) = run(
      at(0) -> send(AtCommand.Reset, "a"),
      at(0) -> send(AtCommand.VoiceMode, "b")
    )
    assertEquals(writes(first), List(AtCommand.Reset))

    val (_, all) = run(
      at(0) -> send(AtCommand.Reset, "a"),
      at(0) -> send(AtCommand.VoiceMode, "b"),
      at(0) -> ok,
      at(0) -> ok
    )
    assertEquals(writes(all), List(AtCommand.Reset, AtCommand.VoiceMode))
    assertEquals(replies(all).map(_._1), List("a", "b"))
  }

  test("a timed-out command lets the next queued one run") {
    val (_, out) = run(
      at(0) -> send(AtCommand.Reset, "a"),
      at(0) -> send(AtCommand.VoiceMode, "b"),
      at(6) -> CoreInput.Tick
    )
    assertEquals(writes(out), List(AtCommand.Reset, AtCommand.VoiceMode))
  }

  test("a finished command reports when it was sent and when it ended") {
    val (_, out) = run(at(1) -> send(AtCommand.Reset, "a"), at(3) -> ok)
    assertEquals(
      out.collect { case f: CoreOutput.CommandFinished[String] => f },
      List(
        CoreOutput.CommandFinished(
          "a",
          AtCommand.Reset,
          at(1),
          at(3),
          Right(())
        )
      )
    )
  }

  test("a timed-out command reports its failure as finished") {
    val (_, out) = run(
      at(0) -> send(AtCommand.VoiceMode, "a"),
      at(5) -> CoreInput.Tick
    )
    assertEquals(
      out.collect { case CoreOutput.CommandFinished(id, _, s, e, r) =>
        (id, s, e, r)
      },
      List(("a", at(0), at(5), Left(ModemError.CommandTimeout("AT+FCLASS=8"))))
    )
  }

  test("logs about a command name the caller that issued it") {
    val (_, out) = run(
      at(0) -> send(AtCommand.Reset, "a"),
      at(0) -> line("ATZ"),
      at(0) -> ok
    )
    val about = out.collect { case CoreOutput.LogDebug(msg, about) =>
      msg.takeWhile(_ != ' ') -> about
    }
    assert(about.contains("modem.write" -> Some("a")))
    assert(about.contains("modem.response" -> Some("a")))
    assert(about.contains("modem.response-not-terminal" -> Some("a")))
  }

  // ---- answering -------------------------------------------------------------

  test("answer while Idle is rejected without writing anything") {
    val (_, out) = run(at(0) -> CoreInput.Submit(Request.Answer, "a"))
    assertEquals(writes(out), Nil)
    assertEquals(
      replies(out),
      List(
        "a" -> Left(
          ModemError.IllegalTransition(ModemState.Idle, Operation.Answer)
        )
      )
    )
  }

  test("answer while Ringing selects the line, and OK goes off-hook") {
    val (m, out) = run(
      at(0) -> ring,
      at(0) -> CoreInput.Submit(Request.Answer, "a"),
      at(0) -> ok
    )
    assertEquals(
      writes(out),
      List(AtCommand.SetLineSelect(AnswerLine.TelephoneLine))
    )
    assertEquals(m.state, ModemState.OffHook)
    assertEquals(replies(out), List("a" -> Right(())))
  }

  test("guards are checked when a queued request runs, not when submitted") {
    val (_, out) = run(
      at(0) -> send(AtCommand.VoiceMode, "init"),
      at(0) -> CoreInput.Submit(Request.Answer, "a"), // queued while Idle
      at(0) -> ring,
      at(0) -> ok // +FCLASS done; Answer now runs in Ringing
    )
    assertEquals(
      writes(out),
      List(
        AtCommand.VoiceMode,
        AtCommand.SetLineSelect(AnswerLine.TelephoneLine)
      )
    )
  }

  // ---- rings -----------------------------------------------------------------

  test("every ring emits RingDetected, even when already Ringing") {
    val (_, out) = run(at(0) -> ring, at(6) -> ring)
    val rings = out.collect { case CoreOutput.Emit(ModemEvent.RingDetected) =>
      ()
    }
    assertEquals(rings.size, 2)
  }

  test("Ringing returns to Idle once rings stop for ringTimeout") {
    val (still, _) = run(at(0) -> ring, at(9) -> CoreInput.Tick)
    assertEquals(still.state, ModemState.Ringing)

    val (m, out) = run(at(0) -> ring, at(11) -> CoreInput.Tick)
    assertEquals(m.state, ModemState.Idle)
    assert(
      out.contains(
        CoreOutput.Emit(
          ModemEvent.StateChanged(ModemState.Ringing, ModemState.Idle)
        )
      )
    )
  }

  test("each ring pushes the ring timeout back") {
    val (m, _) = run(at(0) -> ring, at(6) -> ring, at(12) -> CoreInput.Tick)
    assertEquals(m.state, ModemState.Ringing)
  }

  // ---- voice sessions and DTMF -----------------------------------------------

  test("start voice is only allowed off-hook") {
    val (_, out) =
      run(
        at(0) -> CoreInput.Submit(Request.StartVoice(VoiceSession.Duplex), "v")
      )
    assertEquals(writes(out), Nil)
    assert(replies(out).head._2.isLeft)
  }

  test("CONNECT to +VTR enters VoiceDuplex") {
    val offHook  = CoreModel.initial[String].copy(state = ModemState.OffHook)
    val (m, out) = runFrom(
      offHook,
      at(0) -> CoreInput.Submit(Request.StartVoice(VoiceSession.Duplex), "v"),
      at(0) -> line("CONNECT")
    )
    assertEquals(writes(out), List(AtCommand.VoiceDuplex))
    assertEquals(m.state, ModemState.VoiceDuplex)
  }

  test("ending an active session leaves voice data, then hangs up") {
    val duplex = CoreModel.initial[String].copy(state = ModemState.VoiceDuplex)
    val (m, out) = runFrom(
      duplex,
      at(0) -> CoreInput.Submit(Request.EndVoice(VoiceSession.Duplex), "e")
    )
    assertEquals(writes(out), List(AtCommand.LeaveVoice))
    assertEquals(replies(out), Nil)
    assertEquals(m.state, ModemState.VoiceDuplex)
  }

  test("ATH waits for the modem's OK to DLE ETX") {
    val duplex = CoreModel.initial[String].copy(state = ModemState.VoiceDuplex)
    val (m, out) = runFrom(
      duplex,
      at(0) -> CoreInput.Submit(Request.EndVoice(VoiceSession.Duplex), "e"),
      at(0) -> ok,
      at(0) -> ok
    )
    assertEquals(writes(out), List(AtCommand.LeaveVoice, AtCommand.Hangup))
    assertEquals(replies(out), List("e" -> Right(())))
    assertEquals(m.state, ModemState.Idle)
  }

  test("a modem that never leaves voice data fails the hangup, not ATH") {
    val duplex = CoreModel.initial[String].copy(state = ModemState.VoiceDuplex)
    val (_, out) = runFrom(
      duplex,
      at(0) -> CoreInput.Submit(Request.EndVoice(VoiceSession.Duplex), "e"),
      at(6) -> CoreInput.Tick
    )
    assertEquals(writes(out), List(AtCommand.LeaveVoice))
    assertEquals(
      replies(out),
      List("e" -> Left(ModemError.CommandTimeout("<DLE><ETX>")))
    )
  }

  test("ending a session that already ended just succeeds") {
    val (_, out) =
      run(at(0) -> CoreInput.Submit(Request.EndVoice(VoiceSession.Duplex), "e"))
    assertEquals(writes(out), Nil)
    assertEquals(replies(out), List("e" -> Right(())))
  }

  private val tone = ModemConfig.default.dtmfDuration

  private def toneWrites(digit: DtmfDigit): List[AtCommand] =
    List(
      AtCommand.SetSamplingMethod(VoiceSamplingMethod.Linear8Bit8kHz),
      AtCommand.TransmitTurn,
      AtCommand.PlayDigit(digit, tone),
      AtCommand.SetSamplingMethod(VoiceSamplingMethod.Linear16Bit8kHz)
    )

  test("DTMF during duplex sends the digit as 8-bit audio, then resumes") {
    val duplex = CoreModel.initial[String].copy(state = ModemState.VoiceDuplex)
    val (m, out) = runFrom(
      duplex,
      at(0) -> CoreInput.Submit(Request.Dtmf(DtmfDigit.D6), "d"),
      at(0) -> ok,              // DLE ETX
      at(0) -> ok,              // AT+VSM=128,8000
      at(0) -> line("CONNECT"), // AT+VTX
      at(2) -> ok,              // the tone's DLE ETX
      at(2) -> ok,              // AT+VSM=129,8000
      at(2) -> line("CONNECT")  // AT+VTR
    )
    assertEquals(
      writes(out),
      AtCommand.LeaveVoice :: toneWrites(DtmfDigit.D6) :::
        List(AtCommand.VoiceDuplex)
    )
    // The session's audio is suspended once and resumed once, only by the
    // session's own restart (not by the tone's transmit).
    val audio = out.collect {
      case o @ (CoreOutput.SuspendAudio | CoreOutput.ResumeAudio) => o
    }
    assertEquals(audio, List(CoreOutput.SuspendAudio, CoreOutput.ResumeAudio))
    assert(
      out.indexOf(CoreOutput.SuspendAudio) <
        out.indexOf(CoreOutput.Write(AtCommand.LeaveVoice))
    )
    assertEquals(replies(out), List("d" -> Right(())))
    assertEquals(m.state, ModemState.VoiceDuplex)
  }

  test("the tone's own transmit state ends in off-hook, not in a session") {
    val duplex = CoreModel.initial[String].copy(state = ModemState.VoiceDuplex)
    val (m, _) = runFrom(
      duplex,
      at(0) -> CoreInput.Submit(Request.Dtmf(DtmfDigit.D6), "d"),
      at(0) -> ok,
      at(0) -> ok,
      at(0) -> line("CONNECT")
    )
    assertEquals(m.state, ModemState.VoiceTransmitting)
    val (after, _) = runFrom(m, at(2) -> ok)
    assertEquals(after.state, ModemState.OffHook)
  }

  test("the tone's command is not timed out while it plays") {
    val duplex = CoreModel.initial[String].copy(state = ModemState.VoiceDuplex)
    val (_, out) = runFrom(
      duplex,
      at(0) -> CoreInput.Submit(Request.Dtmf(DtmfDigit.D6), "d"),
      at(0) -> ok,
      at(0) -> ok,
      at(0) -> line("CONNECT"),
      at(5) -> CoreInput.Tick, // 5 s in: the 2.1 s tone is done, OK is late
      at(6) -> CoreInput.Tick
    )
    assertEquals(replies(out), Nil)
    val (_, late) = runFrom(
      CoreModel.initial[String].copy(state = ModemState.VoiceDuplex),
      at(0) -> CoreInput.Submit(Request.Dtmf(DtmfDigit.D6), "d"),
      at(0) -> ok,
      at(0) -> ok,
      at(0) -> line("CONNECT"),
      at(8) -> CoreInput.Tick // past play time (2.1 s) + command timeout (5 s)
    )
    assertEquals(
      replies(late),
      List("d" -> Left(ModemError.CommandTimeout("<play DTMF 6>")))
    )
  }

  test("a rejected sampling change fails the DTMF, and ending hangs up") {
    val duplex = CoreModel.initial[String].copy(state = ModemState.VoiceDuplex)
    val (m, out) = runFrom(
      duplex,
      at(0) -> CoreInput.Submit(Request.Dtmf(DtmfDigit.D6), "d"),
      at(0) -> ok,
      at(0) -> line("ERROR"),
      at(0) -> CoreInput.Submit(Request.EndVoice(VoiceSession.Duplex), "e"),
      at(0) -> ok
    )
    assertEquals(
      writes(out),
      List(
        AtCommand.LeaveVoice,
        AtCommand.SetSamplingMethod(VoiceSamplingMethod.Linear8Bit8kHz),
        AtCommand.Hangup
      )
    )
    assertEquals(
      replies(out),
      List(
        "d" -> Left(
          ModemError.ProtocolError("AT+VSM=128,8000", FailureCode.Error)
        ),
        "e" -> Right(())
      )
    )
    assertEquals(m.state, ModemState.Idle)
  }

  test("a tone that fails after its transmit started still hangs up") {
    val duplex = CoreModel.initial[String].copy(state = ModemState.VoiceDuplex)
    val (m, out) = runFrom(
      duplex,
      at(0) -> CoreInput.Submit(Request.Dtmf(DtmfDigit.D6), "d"),
      at(0) -> ok,
      at(0) -> ok,
      at(0) -> line("CONNECT"),
      at(2) -> line("ERROR"),
      at(2) -> CoreInput.Submit(Request.EndVoice(VoiceSession.Duplex), "e"),
      at(2) -> ok
    )
    assertEquals(writes(out).takeRight(1), List(AtCommand.Hangup))
    assertEquals(m.state, ModemState.Idle)
    assertEquals(replies(out).map(_._1), List("d", "e"))
  }

  test("hangup during voice data leaves voice mode first") {
    val duplex = CoreModel.initial[String].copy(state = ModemState.VoiceDuplex)
    val (_, out) =
      runFrom(duplex, at(0) -> CoreInput.Submit(Request.Hangup, "h"))
    val (_, out2) = runFrom(
      duplex,
      at(0) -> CoreInput.Submit(Request.Hangup, "h"),
      at(0) -> ok
    )
    assertEquals(writes(out), List(AtCommand.LeaveVoice))
    assertEquals(writes(out2), List(AtCommand.LeaveVoice, AtCommand.Hangup))
  }

  test("plain commands are rejected during voice data") {
    val duplex = CoreModel.initial[String].copy(state = ModemState.VoiceDuplex)
    val (_, out) = runFrom(
      duplex,
      at(0) -> CoreInput.Submit(
        Request.Send(AtCommand.VoiceMode, Operation.Initialize),
        "s"
      )
    )
    assertEquals(writes(out), Nil)
    assert(replies(out).head._2.isLeft)
  }

  test("DTMF outside voice mode starts with the 8-bit format") {
    val (_, out) =
      run(at(0) -> CoreInput.Submit(Request.Dtmf(DtmfDigit.D6), "d"))
    assertEquals(writes(out), List(toneWrites(DtmfDigit.D6).head))
  }

  test("DTMF with 8-bit sampling configured does not change the format") {
    val eightBit = ModemConfig.default.withSampling(
      VoiceSamplingMethod.Linear8Bit8kHz
    )
    val (_, out) = ModemCore.step(
      eightBit,
      CoreModel.initial[String],
      0.seconds,
      CoreInput.Submit(Request.Dtmf(DtmfDigit.D6), "d")
    )
    assertEquals(writes(out), List(AtCommand.TransmitTurn))
  }

  /** The USR5637 ends a receive with DLE !, and transmit and duplex with DLE
    * ETX: it ignores DLE ETX in a receive and goes on streaming.
    */
  private def leaveFor(state: ModemState): AtCommand =
    if state == ModemState.VoiceReceiving then AtCommand.LeaveReceive
    else AtCommand.LeaveVoice

  test("each direction is left its own way") {
    assertEquals(AtCommand.LeaveReceive.bytes.toList, List[Byte](0x10, 0x21))
    assertEquals(AtCommand.LeaveVoice.bytes.toList, List[Byte](0x10, 0x03))
    for state <- List(
        ModemState.VoiceReceiving,
        ModemState.VoiceTransmitting,
        ModemState.VoiceDuplex
      )
    do {
      val (_, out) = runFrom(
        CoreModel.initial[String].copy(state = state),
        at(0) -> CoreInput.Submit(Request.Hangup, "h")
      )
      assertEquals(writes(out), List(leaveFor(state)), s"hangup in $state")
    }
  }

  test("a DTMF during receive pauses it with DLE !, not DLE ETX") {
    val (_, out) = runFrom(
      CoreModel.initial[String].copy(state = ModemState.VoiceReceiving),
      at(0) -> CoreInput.Submit(Request.Dtmf(DtmfDigit.D6), "d")
    )
    assertEquals(writes(out), List(AtCommand.LeaveReceive))
  }

  test("ending a session hangs up from whichever direction the modem is in") {
    for {
      state <- List(
        ModemState.VoiceReceiving,
        ModemState.VoiceTransmitting,
        ModemState.VoiceDuplex
      )
      session <- VoiceSession.values.toList
    } {
      val (m, out) = runFrom(
        CoreModel.initial[String].copy(state = state),
        at(0) -> CoreInput.Submit(Request.EndVoice(session), "e"),
        at(0) -> ok, // DLE ETX
        at(0) -> ok  // ATH
      )
      assertEquals(
        writes(out),
        List(leaveFor(state), AtCommand.Hangup),
        s"$session ended in $state"
      )
      assertEquals(m.state, ModemState.Idle)
    }
  }

  test("talk leaves receiving for a transmit turn, keeping the audio open") {
    val receiving =
      CoreModel.initial[String].copy(state = ModemState.VoiceReceiving)
    val (m, out) = runFrom(
      receiving,
      at(0) -> CoreInput.Submit(Request.Talk, "t"),
      at(0) -> ok,
      at(0) -> line("CONNECT")
    )
    assertEquals(
      writes(out),
      List(AtCommand.LeaveReceive, AtCommand.TransmitTurn)
    )
    // Suspended, and not resumed: the session is still receiving, in turns.
    val audio = out.collect {
      case o @ (CoreOutput.SuspendAudio | CoreOutput.ResumeAudio) => o
    }
    assertEquals(audio, List(CoreOutput.SuspendAudio))
    assertEquals(replies(out), List("t" -> Right(())))
    assertEquals(m.state, ModemState.VoiceTransmitting)
  }

  test("listen leaves the transmit turn and resumes receiving") {
    val transmitting =
      CoreModel.initial[String].copy(state = ModemState.VoiceTransmitting)
    val (m, out) = runFrom(
      transmitting,
      at(0) -> CoreInput.Submit(Request.Listen, "l"),
      at(0) -> ok,
      at(0) -> line("CONNECT")
    )
    assertEquals(
      writes(out),
      List(AtCommand.LeaveVoice, AtCommand.VoiceReceive)
    )
    assertEquals(
      out.collect {
        case o @ (CoreOutput.SuspendAudio | CoreOutput.ResumeAudio) => o
      },
      List(CoreOutput.SuspendAudio, CoreOutput.ResumeAudio)
    )
    assertEquals(m.state, ModemState.VoiceReceiving)
  }

  test("talk and listen are rejected outside their states") {
    val offHook   = CoreModel.initial[String].copy(state = ModemState.OffHook)
    val (_, talk) =
      runFrom(offHook, at(0) -> CoreInput.Submit(Request.Talk, "t"))
    val (_, listen) =
      runFrom(offHook, at(0) -> CoreInput.Submit(Request.Listen, "l"))
    assertEquals(writes(talk), Nil)
    assertEquals(
      replies(talk),
      List(
        "t" -> Left(
          ModemError.IllegalTransition(
            ModemState.OffHook,
            Operation.TransmitAudio
          )
        )
      )
    )
    assertEquals(writes(listen), Nil)
    assert(replies(listen).head._2.isLeft)
  }
}
