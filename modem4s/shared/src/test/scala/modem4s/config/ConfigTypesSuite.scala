package modem4s.config

import munit.FunSuite

import scala.concurrent.duration.*

class ConfigTypesSuite extends FunSuite {

  test("every AnswerLine includes the telephone line (T, the +VLS low bit)") {
    assert(AnswerLine.values.forall(line => (line.n & 1) == 1))
  }

  test("Timeout must be strictly positive") {
    assert(Timeout.from(0.seconds).isLeft)
    assert(Timeout.from((-1).second).isLeft)
    assertEquals(Timeout.from(5.seconds).map(_.value), Right(5.seconds))
  }

  test("Tenths accepts whole tenths within 0–25.5 s") {
    assertEquals(Tenths.from(10.seconds).map(_.value), Right(100))
    assertEquals(Tenths.from(0.seconds).map(_.value), Right(0))
    assertEquals(Tenths.from(25500.millis).map(_.value), Right(255))
  }

  test("Tenths rejects out-of-range and sub-tenth durations") {
    assert(Tenths.from(26.seconds).isLeft)
    assert(Tenths.from((-100).millis).isLeft)
    assert(Tenths.from(150.millis).isLeft)
  }

  test("defaults are what the modem was tested with") {
    val cfg = ModemConfig.default
    assertEquals(cfg.answerLine, AnswerLine.TelephoneLine)
    assertEquals(cfg.inactivityTime.value, 100)
    assertEquals(cfg.commandTimeout.value, 5.seconds)
    assertEquals(cfg.ringTimeout.value, 10.seconds)
  }
}
