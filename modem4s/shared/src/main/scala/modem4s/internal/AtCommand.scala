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

/** An AT command (or a voice-data control sequence) the modem is sent. */
private[modem4s] enum AtCommand {
  case Reset, VoiceMode, Hangup, VoiceReceive, VoiceTransmit, VoiceDuplex

  /** A transmit session that is only a turn within another voice session: a
    * DTMF tone's, or the half-duplex session's turn to talk. It is `AT+VTX`
    * too, but it is not the start of a voice session: nothing is resumed or
    * closed when it starts.
    */
  case TransmitTurn

  /** Leaves transmit and duplex voice data: DLE ETX, no AT prefix or CR. The
    * USR modem answers it with a bare OK after its last audio, never a DLE ETX
    * of its own. Duplex does not need the `DLE ^` of the manual.
    */
  case LeaveVoice

  /** Leaves a receive session: `DLE !`. The USR5637 ignores DLE ETX there and
    * goes on streaming audio, so the next command is refused; `DLE !` is
    * answered with a bare OK within 10 ms (measured on the modem).
    */
  case LeaveReceive

  case Dial(number: PhoneNumber)

  /** Takes the line off-hook: in voice mode, this is how a call is answered.
    */
  case SetLineSelect(line: AnswerLine)

  case SetSamplingMethod(vsm: VoiceSamplingMethod)
  case SetTransmitGain(g: Gain)
  case SetReceiveGain(g: Gain)
  case SetMicGain(g: Gain)
  case SetSpeakerGain(g: Gain)
  case SetSilenceDetection(sensitivity: SilenceSensitivity, interval: Tenths)
  case SetFlowControl(fc: FlowControl)
  case SetCallerIdMode(mode: CallerIdMode)
  case SetInactivityTimer(time: Tenths)
  case SetEventMask(mask: EventMask)

  /** A DTMF digit as 8-bit audio, sent in a [[TransmitTurn]] session and ended
    * with DLE ETX (see [[DtmfAudio]] for why not `+VTS`). The shell writes its
    * audio at the pace it plays, then DLE ETX; the modem answers OK.
    */
  case PlayDigit(digit: DtmfDigit, tone: ToneDuration)

  /** A missing second frequency is sent empty (`[f1,,dur]`): the USR modem
    * rejects `0` as out of its 300–3000 Hz range.
    */
  case SendToneFreq(
      freq1: Frequency,
      freq2: Option[Frequency],
      duration: ToneDuration
  )

  /** The command as the modem's documentation writes it. */
  def render: String =
    this match {
      case Reset                  => "ATZ"
      case VoiceMode              => "AT+FCLASS=8"
      case Hangup                 => "ATH"
      case VoiceReceive           => "AT+VRX"
      case VoiceTransmit          => "AT+VTX"
      case VoiceDuplex            => "AT+VTR"
      case TransmitTurn           => "AT+VTX"
      case LeaveVoice             => "<DLE><ETX>"
      case LeaveReceive           => "<DLE>!"
      case Dial(number)           => s"ATD${number.value};"
      case SetLineSelect(line)    => s"AT+VLS=${line.n}"
      case SetSamplingMethod(vsm) => s"AT+VSM=${vsm.methodId},${vsm.sampleRate}"
      case SetTransmitGain(g)     => s"AT+VGT=${g.value}"
      case SetReceiveGain(g)      => s"AT+VGR=${g.value}"
      case SetMicGain(g)          => s"AT+VGM=${g.value}"
      case SetSpeakerGain(g)      => s"AT+VGS=${g.value}"
      case SetSilenceDetection(s, i) => s"AT+VSD=${s.value},${i.value}"
      case SetFlowControl(fc)        =>
        s"AT+IFC=${fc.local.code},${fc.remote.code}"
      case SetCallerIdMode(mode)    => s"AT+VCID=${mode.n}"
      case SetInactivityTimer(time) => s"AT+VIT=${time.value}"
      // Per IS-101, the mask is hex, not decimal (e.g. USR's own docs show
      // "+VEM=FFFFFFFFC") — decimal digits get misparsed as hex characters.
      case SetEventMask(mask)      => f"AT+VEM=${mask.value}%X"
      case PlayDigit(digit, _)     => s"<play DTMF ${digit.code}>"
      case SendToneFreq(f1, f2, d) =>
        val dur = d.hundredths
        f2 match {
          case Some(second) => s"AT+VTS=[${f1.hz},${second.hz},$dur]"
          case None         => s"AT+VTS=[${f1.hz},,$dur]"
        }
    }

  /** The command as sent on the wire: terminated by CR, except DLE ETX. */
  def bytes: Array[Byte] =
    this match {
      case LeaveVoice   => Array[Byte](0x10, 0x03)
      case LeaveReceive => Array[Byte](0x10, 0x21)
      // Written as it plays, then DLE ETX: see ModemLoop.playAtSpeed.
      case PlayDigit(_, _) => Array.emptyByteArray
      case _ => (render + "\r").getBytes(StandardCharsets.US_ASCII)
    }
}

private[modem4s] object AtCommand {

  extension (play: PlayDigit) {

    /** The samples, DLE-escaped for the voice stream. */
    def audio: Array[Byte] =
      DleCodec
        .escape(Chunk.array(DtmfAudio.samples(play.digit, play.tone)))
        .toArray

    def playTime: FiniteDuration = DtmfAudio.playTime(play.tone)
  }
}
