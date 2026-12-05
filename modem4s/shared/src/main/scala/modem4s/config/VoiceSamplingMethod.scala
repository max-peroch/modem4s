package modem4s.config

/** Maps to +VSM=<method>,<sampleRate>.
  *
  * Method IDs 128+ are vendor-defined, not standardized across chipsets —
  * confirmed against a USR5637 (firmware 1.2.23) via `AT+VSM=?`.
  */
enum VoiceSamplingMethod(val methodId: Int, val sampleRate: Int) {
  case Linear8Bit8kHz  extends VoiceSamplingMethod(128, 8000)
  case Linear16Bit8kHz extends VoiceSamplingMethod(129, 8000)
  case ALaw8kHz        extends VoiceSamplingMethod(130, 8000)
  case ULaw8kHz        extends VoiceSamplingMethod(131, 8000)
  case ImaAdpcm8kHz    extends VoiceSamplingMethod(132, 8000)
}
