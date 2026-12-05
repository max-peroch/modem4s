package modem4s.config

import munit.FunSuite

class EventMaskSuite extends FunSuite {

  test("none has value 0") {
    assertEquals(EventMask.none.value, 0x00)
  }

  test("individual masks have expected bit values") {
    assertEquals(EventMask.dtmf.value, 0x01)
    assertEquals(EventMask.tones.value, 0x02)
    assertEquals(EventMask.silence.value, 0x04)
    assertEquals(EventMask.calling.value, 0x08)
    assertEquals(EventMask.hook.value, 0x10)
    assertEquals(EventMask.all.value, 0x1f)
  }

  test("| combines masks") {
    val combined = EventMask.dtmf | EventMask.hook
    assertEquals(combined.value, 0x11)
  }

  test("& intersects masks") {
    val mask = EventMask.all & EventMask.dtmf
    assertEquals(mask.value, 0x01)
  }

  test("from accepts a non-negative mask") {
    assertEquals(EventMask.from(0x13).map(_.value), Right(0x13))
  }

  test("from rejects a negative mask") {
    assert(EventMask.from(-1).isLeft)
  }
}
