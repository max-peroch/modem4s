package modem4s.config

import modem4s.model.ToneDuration

import scala.concurrent.duration.*

/** How to set up the modem and run calls; which port it is on is
  * `modem4s.serial.SerialSettings`'s concern (JVM). Start from
  * [[ModemConfig.default]] and change fields with the `withX` methods; there is
  * no public constructor or `copy`, so fields can be added without breaking
  * callers.
  */
sealed abstract class ModemConfig {
  def gains: GainSettings
  def sampling: VoiceSamplingMethod

  /** Selected on answer, not at init: it takes the line off-hook. */
  def answerLine: AnswerLine

  def silenceDetect: Option[SilenceDetection]

  /** Sent after the reset; None keeps the stored profile's IFC setting. */
  def flowControl: Option[FlowControl]
  def callerIdMode: CallerIdMode

  /** AT+VEM's mask is a modem-specific, largely undocumented IS-101 bitfield;
    * per its own spec it only *disables* events from an all-enabled default, so
    * omitting it (None) keeps every event reported without guessing at values
    * this modem may reject outright.
    */
  def eventMask: Option[EventMask]

  def inactivityTime: Tenths

  /** How long [[modem4s.VoiceModem.sendDtmf]] plays the digit's tone. 1.5 s was
    * recognised every time by a door intercom in testing.
    */
  def dtmfDuration: ToneDuration
  def commandTimeout: Timeout

  /** Used by [[modem4s.VoiceModem.halfDuplexAudio]]. */
  def turnTaking: TurnTaking

  /** Rings arrive ~6s apart; this long without one means the caller hung up.
    */
  def ringTimeout: Timeout

  def withGains(gains: GainSettings): ModemConfig
  def withSampling(sampling: VoiceSamplingMethod): ModemConfig
  def withAnswerLine(answerLine: AnswerLine): ModemConfig
  def withSilenceDetect(silenceDetect: Option[SilenceDetection]): ModemConfig
  def withFlowControl(flowControl: Option[FlowControl]): ModemConfig
  def withCallerIdMode(callerIdMode: CallerIdMode): ModemConfig
  def withEventMask(eventMask: Option[EventMask]): ModemConfig
  def withInactivityTime(inactivityTime: Tenths): ModemConfig
  def withDtmfDuration(dtmfDuration: ToneDuration): ModemConfig
  def withTurnTaking(turnTaking: TurnTaking): ModemConfig
  def withCommandTimeout(commandTimeout: Timeout): ModemConfig
  def withRingTimeout(ringTimeout: Timeout): ModemConfig
}

object ModemConfig {

  /** The settings the USR5637 was tested with. */
  val default: ModemConfig = Impl(
    gains = GainSettings(),
    sampling = VoiceSamplingMethod.Linear16Bit8kHz,
    answerLine = AnswerLine.TelephoneLine,
    silenceDetect = None,
    flowControl = None,
    callerIdMode = CallerIdMode.Formatted,
    eventMask = None,
    inactivityTime = Tenths.trusted(100),
    dtmfDuration = ToneDuration.trusted(1500.millis),
    commandTimeout = Timeout.trusted(5.seconds),
    turnTaking = TurnTaking(),
    ringTimeout = Timeout.trusted(10.seconds)
  )

  private final case class Impl(
      gains: GainSettings,
      sampling: VoiceSamplingMethod,
      answerLine: AnswerLine,
      silenceDetect: Option[SilenceDetection],
      flowControl: Option[FlowControl],
      callerIdMode: CallerIdMode,
      eventMask: Option[EventMask],
      inactivityTime: Tenths,
      dtmfDuration: ToneDuration,
      commandTimeout: Timeout,
      turnTaking: TurnTaking,
      ringTimeout: Timeout
  ) extends ModemConfig {
    override def productPrefix: String = "ModemConfig"

    def withGains(gains: GainSettings): ModemConfig = copy(gains = gains)
    def withSampling(sampling: VoiceSamplingMethod): ModemConfig =
      copy(sampling = sampling)
    def withAnswerLine(answerLine: AnswerLine): ModemConfig =
      copy(answerLine = answerLine)
    def withSilenceDetect(
        silenceDetect: Option[SilenceDetection]
    ): ModemConfig =
      copy(silenceDetect = silenceDetect)
    def withFlowControl(flowControl: Option[FlowControl]): ModemConfig =
      copy(flowControl = flowControl)
    def withCallerIdMode(callerIdMode: CallerIdMode): ModemConfig =
      copy(callerIdMode = callerIdMode)
    def withEventMask(eventMask: Option[EventMask]): ModemConfig =
      copy(eventMask = eventMask)
    def withInactivityTime(inactivityTime: Tenths): ModemConfig =
      copy(inactivityTime = inactivityTime)
    def withDtmfDuration(dtmfDuration: ToneDuration): ModemConfig =
      copy(dtmfDuration = dtmfDuration)
    def withTurnTaking(turnTaking: TurnTaking): ModemConfig =
      copy(turnTaking = turnTaking)
    def withCommandTimeout(commandTimeout: Timeout): ModemConfig =
      copy(commandTimeout = commandTimeout)
    def withRingTimeout(ringTimeout: Timeout): ModemConfig =
      copy(ringTimeout = ringTimeout)
  }
}
