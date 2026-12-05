package modem4s.internal

import modem4s.model.DtmfDigit

/** Events embedded in the DLE-shielded voice stream (ITU-T V.253 §9.2.1) */
private[modem4s] enum DleEvent {
  case DtmfTone(digit: DtmfDigit)
  case AnswerTone        // 'a' — 2100 Hz answer tone
  case BusyTone          // 'b'
  case DataCallingTone   // 'c' — CNG 1100 Hz
  case FaxCallingTone    // 'f' — CED
  case OnHook            // 'h' — remote hangup
  case OffHook           // 'H'
  case RingDetected      // 'R'
  case SilenceDetected   // 's'
  case EndOfTransmission // 0x03 (ETX) — voice data stream ends
}

private[modem4s] object DleEvent {
  def fromByte(b: Byte): Option[DleEvent] = {
    val c = b.toChar
    DtmfDigit.fromChar(c).map(DtmfTone.apply).orElse {
      c match {
        case 'a'      => Some(AnswerTone)
        case 'b'      => Some(BusyTone)
        case 'c'      => Some(DataCallingTone)
        case 'f'      => Some(FaxCallingTone)
        case 'h'      => Some(OnHook)
        case 'H'      => Some(OffHook)
        case 'R'      => Some(RingDetected)
        case 's'      => Some(SilenceDetected)
        case '\u0003' => Some(EndOfTransmission) // ETX
        case _        => None
      }
    }
  }
}
