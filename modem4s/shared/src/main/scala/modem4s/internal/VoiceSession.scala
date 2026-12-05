package modem4s.internal

import modem4s.{ModemState, Operation}

/** A voice-data session: the command that starts it, the state it puts the
  * modem in, and the operation that opens it.
  */
private[modem4s] enum VoiceSession(
    val command: AtCommand,
    val state: ModemState,
    val operation: Operation
) {
  case Receive
      extends VoiceSession(
        AtCommand.VoiceReceive,
        ModemState.VoiceReceiving,
        Operation.ReceiveAudio
      )
  case Transmit
      extends VoiceSession(
        AtCommand.VoiceTransmit,
        ModemState.VoiceTransmitting,
        Operation.TransmitAudio
      )
  case Duplex
      extends VoiceSession(
        AtCommand.VoiceDuplex,
        ModemState.VoiceDuplex,
        Operation.DuplexAudio
      )

  /** Whether the session reads audio, and so needs the single receive sink. */
  def receives: Boolean = this != Transmit
}
