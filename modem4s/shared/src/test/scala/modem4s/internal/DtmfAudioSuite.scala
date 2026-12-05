package modem4s.internal

import modem4s.config.ModemConfig
import modem4s.model.DtmfDigit
import munit.FunSuite

class DtmfAudioSuite extends FunSuite {

  private val tone = ModemConfig.default.dtmfDuration // 1.5 s

  private def samples(digit: DtmfDigit): Array[Byte] =
    DtmfAudio.samples(digit, tone)

  /** Signal power at `hz` (Goertzel), over the tone part only. */
  private def power(bytes: Array[Byte], hz: Double): Double = {
    val body     = bytes.slice(2400, 2400 + 12000).map(b => (b & 0xff) - 128.0)
    val coeff    = 2 * math.cos(2 * math.Pi * hz / DtmfAudio.sampleRate)
    val (s1, s2) = body.foldLeft((0.0, 0.0)) { case ((p1, p2), x) =>
      (x + coeff * p1 - p2, p1)
    }
    s1 * s1 + s2 * s2 - coeff * s1 * s2
  }

  test("lead-in, the tone and the trailing silence add up to the play time") {
    assertEquals(samples(DtmfDigit.D6).length, 2400 + 12000 + 2400)
    assertEquals(DtmfAudio.playTime(tone).toMillis, 2100L)
  }

  test("the lead-in and the trailing silence are the unsigned mid-level") {
    val s = samples(DtmfDigit.D6)
    assert(s.take(2400).forall(_ == 0x80.toByte))
    assert(s.takeRight(2400).forall(_ == 0x80.toByte))
  }

  test("the tone peaks near -20 dBFS and never reaches the 8-bit limits") {
    val deviations = samples(DtmfDigit.D6).map(b => math.abs((b & 0xff) - 128))
    assert(deviations.max >= 10 && deviations.max <= 13, deviations.max)
  }

  test("digit 6 is 770 Hz plus 1477 Hz and little else") {
    val s      = samples(DtmfDigit.D6)
    val wanted = List(770.0, 1477.0).map(power(s, _))
    val others =
      List(697.0, 852.0, 941.0, 1209.0, 1336.0, 1633.0).map(power(s, _))
    assert(wanted.min > 20 * others.max, (wanted, others))
  }

  test("every digit has its own pair of tones") {
    val spectra = DtmfDigit.values.map { d =>
      val s = samples(d)
      List(697.0, 770.0, 852.0, 941.0, 1209.0, 1336.0, 1477.0, 1633.0)
        .map(power(s, _))
        .zipWithIndex
        .sortBy(-_._1)
        .take(2)
        .map(_._2)
        .toSet
    }
    assertEquals(spectra.toSet.size, DtmfDigit.values.length)
  }

  test("matches the reference tone a door intercom recognised on the USR5637") {
    // Reference values from the Python test script (dtmf6(1500, -20), sent as
    // 8-bit linear) that was used on the hardware: the same bytes, to the
    // sample.
    val s = samples(DtmfDigit.D6)
    assertEquals(s.map(_ & 0xff).sum, 2144433)
    assertEquals(
      s.slice(2500, 2510).map(_ & 0xff).toList,
      List(124, 116, 116, 125, 134, 136, 131, 127, 129, 132)
    )
  }

  test("a 0x10 sample would be escaped for the voice stream") {
    val play: AtCommand.PlayDigit = AtCommand.PlayDigit(DtmfDigit.D6, tone)
    val raw                       = samples(DtmfDigit.D6)
    assertEquals(
      play.audio.length,
      raw.length + raw.count(_ == 0x10.toByte)
    )
    // The tone has no wire form of its own: the shell writes `audio` as it
    // plays, then DLE ETX.
    assert(play.bytes.isEmpty)
  }
}
