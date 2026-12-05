package modem4s.internal

import fs2.Chunk
import modem4s.config.VoiceSamplingMethod
import munit.FunSuite

class SpeechLevelSuite extends FunSuite {

  import VoiceSamplingMethod.*

  private def level(bytes: Seq[Int], method: VoiceSamplingMethod): Double =
    SpeechLevel.rmsDbfs(Chunk.from(bytes.map(_.toByte)), method)

  test("no audio and digital silence are negative infinity") {
    assertEquals(
      SpeechLevel.rmsDbfs(Chunk.empty, Linear16Bit8kHz),
      Double.NegativeInfinity
    )
    assertEquals(
      level(Seq.fill(40)(0), Linear16Bit8kHz),
      Double.NegativeInfinity
    )
    assertEquals(
      level(Seq.fill(40)(0x80), Linear8Bit8kHz),
      Double.NegativeInfinity
    )
    assertEquals(level(Seq.fill(40)(0xff), ULaw8kHz), Double.NegativeInfinity)
  }

  test("16-bit samples are little-endian and signed") {
    // 0x4000 is half of full scale: -6 dBFS, whatever the sign.
    assertEqualsDouble(
      level(Seq.fill(20)(Seq(0x00, 0x40)).flatten, Linear16Bit8kHz),
      -6.02,
      0.05
    )
    assertEqualsDouble(
      level(Seq.fill(20)(Seq(0x00, 0xc0)).flatten, Linear16Bit8kHz),
      -6.02,
      0.05
    )
  }

  test("8-bit samples are unsigned around 128") {
    assertEqualsDouble(level(Seq.fill(20)(0xc0), Linear8Bit8kHz), -6.02, 0.05)
    assertEqualsDouble(level(Seq.fill(20)(0x40), Linear8Bit8kHz), -6.02, 0.05)
  }

  test("u-law and A-law decode to the G.711 levels") {
    // µ-law 0x00 is the most negative sample, -32124.
    assertEqualsDouble(level(Seq.fill(20)(0x00), ULaw8kHz), -0.17, 0.05)
    // A-law 0xAA is the most positive sample, near full scale.
    assert(level(Seq.fill(20)(0xaa), ALaw8kHz) > -1.0)
    // Both are near silence at their midpoint codes.
    assert(level(Seq.fill(20)(0xd5), ALaw8kHz) < -70.0)
  }

  test("ADPCM cannot be measured") {
    assert(!SpeechLevel.supports(ImaAdpcm8kHz))
    assert(
      List(Linear8Bit8kHz, Linear16Bit8kHz, ALaw8kHz, ULaw8kHz).forall(
        SpeechLevel.supports
      )
    )
  }

  test("a chunk's length is how long it plays") {
    import scala.concurrent.duration.*
    assertEquals(SpeechLevel.duration(160, Linear8Bit8kHz), 20.millis)
    assertEquals(SpeechLevel.duration(160, ULaw8kHz), 20.millis)
    assertEquals(SpeechLevel.duration(320, Linear16Bit8kHz), 20.millis)
  }
}
