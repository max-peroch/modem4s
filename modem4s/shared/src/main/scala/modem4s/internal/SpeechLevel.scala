package modem4s.internal

import fs2.Chunk
import modem4s.config.VoiceSamplingMethod

import scala.concurrent.duration.*

/** How loud a piece of voice audio is, and how long it plays, for the sampling
  * methods whose samples can be read without a decoder state (IMA ADPCM
  * cannot).
  */
private[modem4s] object SpeechLevel {

  def supports(method: VoiceSamplingMethod): Boolean =
    method != VoiceSamplingMethod.ImaAdpcm8kHz

  private def bytesPerSample(method: VoiceSamplingMethod): Int =
    method match {
      case VoiceSamplingMethod.Linear16Bit8kHz => 2
      case _                                   => 1
    }

  /** How long `bytes` of audio play. */
  def duration(bytes: Int, method: VoiceSamplingMethod): FiniteDuration =
    (bytes.toLong * 1000000 /
      (bytesPerSample(method) * method.sampleRate)).micros

  /** The RMS level of `audio`, in dBFS of 16-bit samples (negative infinity for
    * digital silence, or no audio).
    */
  def rmsDbfs(audio: Chunk[Byte], method: VoiceSamplingMethod): Double = {
    val samples = decode(audio.toArray, method)
    if samples.isEmpty then Double.NegativeInfinity
    else {
      val meanSquare = samples.iterator.map(s => s.toDouble * s).sum /
        samples.length
      10 * math.log10(meanSquare / (32768.0 * 32768.0))
    }
  }

  /** The audio as 16-bit samples. */
  private def decode(
      bytes: Array[Byte],
      method: VoiceSamplingMethod
  ): Array[Int] =
    method match {
      case VoiceSamplingMethod.Linear8Bit8kHz =>
        bytes.map(b => ((b & 0xff) - 128) << 8)
      case VoiceSamplingMethod.Linear16Bit8kHz =>
        Array.tabulate(bytes.length / 2)(i =>
          ((bytes(2 * i + 1) << 8) | (bytes(2 * i) & 0xff)).toShort.toInt
        )
      case VoiceSamplingMethod.ULaw8kHz     => bytes.map(b => ulaw(b & 0xff))
      case VoiceSamplingMethod.ALaw8kHz     => bytes.map(b => alaw(b & 0xff))
      case VoiceSamplingMethod.ImaAdpcm8kHz => Array.empty[Int]
    }

  /** G.711 µ-law. */
  private def ulaw(coded: Int): Int = {
    val b        = ~coded & 0xff
    val exponent = (b >> 4) & 7
    val mantissa = b & 0x0f
    val sample   = (((mantissa << 3) + 0x84) << exponent) - 0x84
    if (b & 0x80) != 0 then -sample else sample
  }

  /** G.711 A-law. */
  private def alaw(coded: Int): Int = {
    val b        = coded ^ 0x55
    val segment  = (b & 0x70) >> 4
    val mantissa = (b & 0x0f) << 4
    val sample   =
      if segment == 0 then mantissa + 8
      else (mantissa + 0x108) << (segment - 1)
    if (b & 0x80) != 0 then sample else -sample
  }
}
