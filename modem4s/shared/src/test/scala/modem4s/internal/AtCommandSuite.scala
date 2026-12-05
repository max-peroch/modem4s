package modem4s.internal

import munit.FunSuite
import modem4s.model.ToneDuration
import modem4s.model.{Frequency, PhoneNumber}
import modem4s.config.EventMask

class AtCommandSuite extends FunSuite {

  /** Durations are sent in hundredths of a second. */
  private def tone(d: scala.concurrent.duration.FiniteDuration): ToneDuration =
    ToneDuration.from(d).fold(fail(_), identity)

  import scala.concurrent.duration.*

  test("Reset renders ATZ") {
    assertEquals(AtCommand.Reset.render, "ATZ")
  }

  test("VoiceMode renders AT+FCLASS=8") {
    assertEquals(AtCommand.VoiceMode.render, "AT+FCLASS=8")
  }

  test("Hangup renders ATH") {
    assertEquals(AtCommand.Hangup.render, "ATH")
  }

  test("VoiceReceive renders AT+VRX") {
    assertEquals(AtCommand.VoiceReceive.render, "AT+VRX")
  }

  test("VoiceTransmit renders AT+VTX") {
    assertEquals(AtCommand.VoiceTransmit.render, "AT+VTX")
  }

  test("VoiceDuplex renders AT+VTR") {
    assertEquals(AtCommand.VoiceDuplex.render, "AT+VTR")
  }

  test("Dial renders ATD<number>;") {
    val num =
      PhoneNumber.from("+15551234567").getOrElse(fail("invalid test fixture"))
    assertEquals(AtCommand.Dial(num).render, "ATD+15551234567;")
  }

  test("SetFlowControl renders each direction's +IFC number") {
    import modem4s.config.FlowControl
    import FlowControl.Mode.*
    assertEquals(AtCommand.SetFlowControl(FlowControl()).render, "AT+IFC=0,0")
    assertEquals(
      AtCommand.SetFlowControl(FlowControl(Software, Hardware)).render,
      "AT+IFC=1,2"
    )
    assertEquals(
      AtCommand.SetFlowControl(FlowControl(Hardware, Software)).render,
      "AT+IFC=2,1"
    )
  }

  test("SetEventMask renders AT+VEM=<hex>") {
    assertEquals(AtCommand.SetEventMask(EventMask.dtmf).render, "AT+VEM=1")
    assertEquals(AtCommand.SetEventMask(EventMask.all).render, "AT+VEM=1F")
  }

  test("SendToneFreq with two frequencies") {
    val freq1 = Frequency.from(350).fold(fail(_), identity)
    val freq2 = Frequency.from(440).fold(fail(_), identity)
    assertEquals(
      AtCommand.SendToneFreq(freq1, Some(freq2), tone(1.second)).render,
      "AT+VTS=[350,440,100]"
    )
  }

  test("SendToneFreq with one frequency omits second") {
    val freq = Frequency.from(1000).fold(fail(_), identity)
    assertEquals(
      AtCommand.SendToneFreq(freq, None, tone(500.millis)).render,
      "AT+VTS=[1000,,50]"
    )
  }
}
