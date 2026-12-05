package modem4s.model

import munit.FunSuite

class FrequencySuite extends FunSuite {

  test("apply accepts zero") {
    assert(Frequency.from(0).isRight)
  }

  test("apply accepts upper bound") {
    assert(Frequency.from(3999).isRight)
  }

  test("apply accepts mid-range value") {
    assert(Frequency.from(1000).isRight)
  }

  test("apply rejects negative value") {
    assert(Frequency.from(-1).isLeft)
  }

  test("apply rejects value above upper bound") {
    assert(Frequency.from(4000).isLeft)
  }

  test("apply error message includes the rejected value") {
    assertEquals(
      Frequency.from(-1),
      Left("Frequency must be 0-3999 Hz, got -1")
    )
  }

  test("hz extension returns the underlying value") {
    val f = Frequency.from(440).fold(fail(_), identity)
    assertEquals(f.hz, 440)
  }

  test("predefined constants are within valid range") {
    assert(Frequency.from(Frequency.dtmfRowLow.hz).isRight)
    assert(Frequency.from(Frequency.dtmfRowHigh.hz).isRight)
    assert(Frequency.from(Frequency.cng.hz).isRight)
    assert(Frequency.from(Frequency.ced.hz).isRight)
    assert(Frequency.from(Frequency.busy.hz).isRight)
  }

  test("predefined constant values are correct") {
    assertEquals(Frequency.dtmfRowLow.hz, 697)
    assertEquals(Frequency.dtmfRowHigh.hz, 1633)
    assertEquals(Frequency.cng.hz, 1100)
    assertEquals(Frequency.ced.hz, 2100)
    assertEquals(Frequency.busy.hz, 480)
  }
}
