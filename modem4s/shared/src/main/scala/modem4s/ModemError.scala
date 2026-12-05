package modem4s

import cats.Show

import scala.util.control.NoStackTrace

/** Commands appear as the text sent to the modem (e.g. `AT+VLS=1`): that is
  * what identifies them in the modem's own documentation.
  */
enum ModemError(msg: String, cause: Option[Throwable] = None)
    extends RuntimeException(msg, cause.orNull)
    with NoStackTrace {

  /** A defect: something other than a modem or port error ended the loop. */
  case Unexpected(underlying: Throwable)
      extends ModemError(
        s"Unexpected modem failure: ${underlying.getMessage}",
        Some(underlying)
      )

  /** The link to the modem failed (unplugged, write error…); the modem is gone.
    * `cause` is the transport's own error, e.g. serial4s's
    * `SerialException.Read` when the device went away.
    */
  case PortFailed(cause: Throwable)
      extends ModemError(
        s"Modem link failed: ${cause.getMessage}",
        Some(cause)
      )

  /** A request was made after the modem was released. */
  case Closed extends ModemError("Modem is closed")

  /** The modem answered `command` with a failure result code. */
  case ProtocolError(command: String, code: FailureCode)
      extends ModemError(s"$command failed: ${code.text}")

  case CommandTimeout(command: String)
      extends ModemError(s"Timeout waiting for response to: $command")

  case IllegalTransition(from: ModemState, operation: Operation)
      extends ModemError(s"Cannot ${operation.description} in state $from")

  /** A receiving voice session is already open; only one can read the audio.
    */
  case AudioSessionBusy
      extends ModemError("A receiving voice session is already open")

  /** Half-duplex audio listens to the audio it is given, which it cannot do for
    * this sampling method.
    */
  case UnsupportedAudio(method: config.VoiceSamplingMethod)
      extends ModemError(
        s"Half-duplex audio cannot detect speech in $method audio"
      )

  case InitializationFailed(command: String, reason: ModemError)
      extends ModemError(
        s"Initialization failed at '$command': ${reason.getMessage}",
        Some(reason)
      )
}

object ModemError {
  given Show[ModemError] = Show.show(_.getMessage)
}
