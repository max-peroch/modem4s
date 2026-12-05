package modem4s.config

import munit.FunSuite

class SilenceSensitivitySuite extends FunSuite {

  test("disabled and default have expected values") {
    assertEquals(SilenceSensitivity.disabled.value, 0)
    assertEquals(SilenceSensitivity.default.value, 16)
  }

  test("from accepts boundary values") {
    assert(SilenceSensitivity.from(0).isRight)
    assert(SilenceSensitivity.from(31).isRight)
  }

  test("from rejects values out of range") {
    assert(SilenceSensitivity.from(-1).isLeft)
    assert(SilenceSensitivity.from(32).isLeft)
  }
}
