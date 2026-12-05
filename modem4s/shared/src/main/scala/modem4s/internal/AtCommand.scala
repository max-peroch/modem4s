package modem4s.internal

import java.nio.charset.StandardCharsets

import fs2.Chunk

import modem4s.config.{
  AnswerLine,
  CallerIdMode,
  EventMask,
  FlowControl,
  Gain,
  SilenceSensitivity,
  Tenths,
  VoiceSamplingMethod
}
import modem4s.model.{DtmfDigit, Frequency, PhoneNumber, ToneDuration}

import scala.concurrent.duration.FiniteDuration

private[modem4s] sealed trait AtCommand {
  def render: String

  /** The command as sent on the wire: terminated by CR, except DLE ETX. */
  final def bytes: Array[Byte] =
    this match {
      case AtCommand.LeaveVoice   => Array[Byte](0x10, 0x03)
      case AtCommand.LeaveReceive => Array[Byte](0x10, 0x21)
      // Written as it plays, then DLE ETX: see ModemLoop.playAtSpeed.
      case _: AtCommand.PlayDigit => Array.emptyByteArray
      case _ => (render + "\r").getBytes(StandardCharsets.US_ASCII)
    }
}

private[modem4s] object AtCommand {
  case object Reset         extends AtCommand { def render = "ATZ"         }
  case object VoiceMode     extends AtCommand { def render = "AT+FCLASS=8" }
  case object Hangup        extends AtCommand { def render = "ATH"         }
  case object VoiceReceive  extends AtCommand { def render = "AT+VRX"      }
  case object VoiceTransmit extends AtCommand { def render = "AT+VTX"      }
  case object VoiceDuplex   extends AtCommand { def render = "AT+VTR"      }

  /** A transmit session that is only a turn within another voice session: a
    * DTMF tone's, or the half-duplex session's turn to talk. It is `AT+VTX`
    * too, but it is not the start of a voice session: nothing is resumed or
    * closed when it starts.
    */
  case object TransmitTurn extends AtCommand { def render = "AT+VTX" }

  /** Leaves transmit and duplex voice data: DLE ETX, no AT prefix or CR. The
    * USR modem answers it with a bare OK after its last audio, never a DLE ETX
    * of its own. Duplex does not need the `DLE ^` of the manual.
    */
  case object LeaveVoice extends AtCommand { def render = "<DLE><ETX>" }

  /** Leaves a receive session: `DLE !`. The USR5637 ignores DLE ETX there and
    * goes on streaming audio, so the next command is refused; `DLE !` is
    * answered with a bare OK within 10 ms (measured on the modem).
    */
  case object LeaveReceive extends AtCommand { def render = "<DLE>!" }

  final case class Dial(number: PhoneNumber) extends AtCommand {
    def render = s"ATD${number.value};"
  }

  /** Takes the line off-hook: in voice mode, this is how a call is answered.
    */
  final case class SetLineSelect(line: AnswerLine) extends AtCommand {
    def render = s"AT+VLS=${line.n}"
  }

  final case class SetSamplingMethod(vsm: VoiceSamplingMethod)
      extends AtCommand {
    def render = s"AT+VSM=${vsm.methodId},${vsm.sampleRate}"
  }

  final case class SetTransmitGain(g: Gain) extends AtCommand {
    def render = s"AT+VGT=${g.value}"
  }

  final case class SetReceiveGain(g: Gain) extends AtCommand {
    def render = s"AT+VGR=${g.value}"
  }

  final case class SetMicGain(g: Gain) extends AtCommand {
    def render = s"AT+VGM=${g.value}"
  }

  final case class SetSpeakerGain(g: Gain) extends AtCommand {
    def render = s"AT+VGS=${g.value}"
  }

  final case class SetSilenceDetection(
      sensitivity: SilenceSensitivity,
      interval: Tenths
  ) extends AtCommand {
    def render = s"AT+VSD=${sensitivity.value},${interval.value}"
  }

  final case class SetFlowControl(fc: FlowControl) extends AtCommand {
    def render = s"AT+IFC=${fc.local},${fc.remote}"
  }

  final case class SetCallerIdMode(mode: CallerIdMode) extends AtCommand {
    def render = s"AT+VCID=${mode.n}"
  }

  final case class SetInactivityTimer(time: Tenths) extends AtCommand {
    def render = s"AT+VIT=${time.value}"
  }

  final case class SetEventMask(mask: EventMask) extends AtCommand {
    // Per IS-101, the mask is hex, not decimal (e.g. USR's own docs show
    // "+VEM=FFFFFFFFC") — decimal digits get misparsed as hex characters.
    def render = f"AT+VEM=${mask.value}%X"
  }

  /** A DTMF digit as 8-bit audio, sent in a [[TransmitTurn]] session and ended
    * with DLE ETX (see [[DtmfAudio]] for why not `+VTS`). The shell writes
    * [[audio]] at the pace it plays, then DLE ETX; the modem answers OK.
    */
  final case class PlayDigit(digit: DtmfDigit, tone: ToneDuration)
      extends AtCommand {
    def render = s"<play DTMF ${digit.code}>"

    /** The samples, DLE-escaped for the voice stream. */
    def audio: Array[Byte] =
      DleCodec.escape(Chunk.array(DtmfAudio.samples(digit, tone))).toArray

    def playTime: FiniteDuration = DtmfAudio.playTime(tone)
  }

  /** A missing second frequency is sent empty (`[f1,,dur]`): the USR modem
    * rejects `0` as out of its 300–3000 Hz range.
    */
  final case class SendToneFreq(
      freq1: Frequency,
      freq2: Option[Frequency],
      duration: ToneDuration
  ) extends AtCommand {
    def render = {
      val dur = duration.hundredths
      freq2 match {
        case Some(f2) => s"AT+VTS=[${freq1.hz},${f2.hz},$dur]"
        case None     => s"AT+VTS=[${freq1.hz},,$dur]"
      }
    }
  }
}
