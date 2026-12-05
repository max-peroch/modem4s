package modem4s.config

import munit.FunSuite

class GainSuite extends FunSuite {

  test("min, max, default have expected values") {
    assertEquals(Gain.min.value, 0)
    assertEquals(Gain.max.value, 255)
    assertEquals(Gain.default.value, 128)
  }

  test("apply accepts boundary values") {
    assertEquals(Gain(0).value, 0)
    assertEquals(Gain(255).value, 255)
  }

  test("from accepts values in range") {
    assertEquals(Gain.from(0), Right(Gain(0)))
    assertEquals(Gain.from(255), Right(Gain(255)))
  }

  test("from rejects values out of range") {
    assert(Gain.from(-1).isLeft)
    assert(Gain.from(256).isLeft)
  }
}
