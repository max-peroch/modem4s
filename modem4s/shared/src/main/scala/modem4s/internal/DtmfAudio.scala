package modem4s.internal

import modem4s.model.{DtmfDigit, ToneDuration}

import scala.concurrent.duration.*

/** A DTMF digit as audio samples, for [[AtCommand.PlayDigit]].
  *
  * The USR5637 never opened a door intercom with `+VTS`, and its 16-bit
  * transmit path distorts a two-tone signal; the same tone sent as 8-bit
  * unsigned linear PCM (`+VSM=128`) was recognised every time, so that is the
  * format produced here: 8 kHz, the two tones summed at -20 dBFS peak, with 5
  * ms ramps. Silence before and after keeps the modem's transmit start and end
  * clear of the tone.
  */
private[modem4s] object DtmfAudio {
  val sampleRate: Int = 8000

  /** Silence sent before the tone: the far end misses the first moments of a
    * transmit.
    */
  val leadIn: FiniteDuration = 300.millis

  /** Silence after the tone, before the end of transmit. */
  val trail: FiniteDuration = 300.millis

  private val peakDbfs: Double = -20.0
  private val rampSamples: Int = 40
  private val silence: Byte    = 0x80.toByte

  /** The row and column frequency (Hz) of a digit's two tones. */
  private def frequencies(digit: DtmfDigit): (Double, Double) = {
    import DtmfDigit.*
    val (row, column) = digit match {
      case D1   => (697, 1209)
      case D2   => (697, 1336)
      case D3   => (697, 1477)
      case A    => (697, 1633)
      case D4   => (770, 1209)
      case D5   => (770, 1336)
      case D6   => (770, 1477)
      case B    => (770, 1633)
      case D7   => (852, 1209)
      case D8   => (852, 1336)
      case D9   => (852, 1477)
      case C    => (852, 1633)
      case Star => (941, 1209)
      case D0   => (941, 1336)
      case Hash => (941, 1477)
      case D    => (941, 1633)
    }
    (row.toDouble, column.toDouble)
  }

  /** Lead-in silence, the tone, trailing silence; unsigned 8-bit samples (not
    * yet escaped for the DLE-shielded stream).
    */
  def samples(digit: DtmfDigit, tone: ToneDuration): Array[Byte] = {
    val (row, column)        = frequencies(digit)
    val lead                 = count(leadIn)
    val body                 = count(tone.duration)
    val amplitude            = 32767 * math.pow(10, peakDbfs / 20) / 2
    def sample(i: Int): Byte = {
      val n = i - lead
      if n < 0 || n >= body then silence
      else {
        val ramp =
          math.min(1.0, math.min(n, body - 1 - n).toDouble / rampSamples)
        val t = n.toDouble / sampleRate
        val v = ramp * amplitude *
          (math.sin(2 * math.Pi * row * t) + math.sin(2 * math.Pi * column * t))
        (128 + (v.toInt >> 8)).max(0).min(255).toByte
      }
    }
    Array.tabulate(lead + body + count(trail))(sample)
  }

  /** How long the whole signal plays. */
  def playTime(tone: ToneDuration): FiniteDuration =
    leadIn + tone.duration + trail

  private def count(d: FiniteDuration): Int =
    (d.toMillis * sampleRate / 1000).toInt
}
