package modem4s.internal

import munit.FunSuite
import modem4s.model.DtmfDigit

class DleEventSuite extends FunSuite {

  test("fromByte maps 'h' to OnHook") {
    assertEquals(DleEvent.fromByte('h'.toByte), Some(DleEvent.OnHook))
  }

  test("fromByte maps 'H' to OffHook") {
    assertEquals(DleEvent.fromByte('H'.toByte), Some(DleEvent.OffHook))
  }

  test("fromByte maps 'R' to RingDetected") {
    assertEquals(DleEvent.fromByte('R'.toByte), Some(DleEvent.RingDetected))
  }

  test("fromByte maps 's' to SilenceDetected") {
    assertEquals(DleEvent.fromByte('s'.toByte), Some(DleEvent.SilenceDetected))
  }

  test("fromByte maps 'a' to AnswerTone") {
    assertEquals(DleEvent.fromByte('a'.toByte), Some(DleEvent.AnswerTone))
  }

  test("fromByte maps 'b' to BusyTone") {
    assertEquals(DleEvent.fromByte('b'.toByte), Some(DleEvent.BusyTone))
  }

  test("fromByte maps 'c' to DataCallingTone") {
    assertEquals(DleEvent.fromByte('c'.toByte), Some(DleEvent.DataCallingTone))
  }

  test("fromByte maps 'f' to FaxCallingTone") {
    assertEquals(DleEvent.fromByte('f'.toByte), Some(DleEvent.FaxCallingTone))
  }

  test("fromByte maps 0x03 to EndOfTransmission") {
    assertEquals(
      DleEvent.fromByte(0x03.toByte),
      Some(DleEvent.EndOfTransmission)
    )
  }

  test("fromByte maps DTMF digit chars to DtmfTone") {
    assertEquals(
      DleEvent.fromByte('5'.toByte),
      Some(DleEvent.DtmfTone(DtmfDigit.D5))
    )
    assertEquals(
      DleEvent.fromByte('#'.toByte),
      Some(DleEvent.DtmfTone(DtmfDigit.Hash))
    )
    assertEquals(
      DleEvent.fromByte('*'.toByte),
      Some(DleEvent.DtmfTone(DtmfDigit.Star))
    )
    assertEquals(
      DleEvent.fromByte('A'.toByte),
      Some(DleEvent.DtmfTone(DtmfDigit.A))
    )
  }

  test("fromByte returns None for unknown bytes") {
    assertEquals(DleEvent.fromByte(0x7f.toByte), None)
    assertEquals(DleEvent.fromByte('Z'.toByte), None)
  }
}
