package modem4s.model

import munit.FunSuite

import scala.concurrent.duration.*

class ToneDurationSuite extends FunSuite {

  test("durations are sent in hundredths of a second") {
    assertEquals(ToneDuration.from(1.second).map(_.hundredths), Right(100))
    assertEquals(ToneDuration.from(250.millis).map(_.hundredths), Right(25))
  }

  test("the modem's range is 0–4 s") {
    assertEquals(ToneDuration.from(4.seconds).map(_.hundredths), Right(400))
    assert(ToneDuration.from(4010.millis).isLeft)
    assert(ToneDuration.from((-10).millis).isLeft)
  }

  test("finer than a hundredth is rejected, not rounded") {
    assert(ToneDuration.from(15.millis).isLeft)
  }
}
