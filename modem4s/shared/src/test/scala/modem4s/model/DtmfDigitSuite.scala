package modem4s.model

import munit.FunSuite

class DtmfDigitSuite extends FunSuite {

  test("fromChar resolves digits") {
    assertEquals(DtmfDigit.fromChar('0'), Some(DtmfDigit.D0))
    assertEquals(DtmfDigit.fromChar('9'), Some(DtmfDigit.D9))
  }

  test("fromChar resolves letters A-D") {
    assertEquals(DtmfDigit.fromChar('A'), Some(DtmfDigit.A))
    assertEquals(DtmfDigit.fromChar('D'), Some(DtmfDigit.D))
  }

  test("fromChar resolves star and hash") {
    assertEquals(DtmfDigit.fromChar('*'), Some(DtmfDigit.Star))
    assertEquals(DtmfDigit.fromChar('#'), Some(DtmfDigit.Hash))
  }

  test("fromChar rejects lowercase letters") {
    assertEquals(DtmfDigit.fromChar('a'), None)
  }

  test("fromChar rejects unrelated characters") {
    assertEquals(DtmfDigit.fromChar('x'), None)
  }

  test("code round-trips through fromChar") {
    DtmfDigit.values.foreach { d =>
      assertEquals(DtmfDigit.fromChar(d.code), Some(d))
    }
  }
}
