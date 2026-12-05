package modem4s.internal

import modem4s.{ModemError, ModemEvent}

import scala.concurrent.duration.FiniteDuration

/** Effects requested by [[ModemCore]], carried out in order by the shell. */
private[modem4s] enum CoreOutput[+R] {

  /** Send an AT command. */
  case Write(cmd: AtCommand)

  /** The voice session is about to leave voice data only for a moment: keep its
    * received audio open over the modem's end of voice data, and drop audio
    * sent meanwhile, which the modem would read as commands.
    */
  case SuspendAudio

  /** A voice session (re)started: audio flows both ways again. */
  case ResumeAudio

  case Emit(event: ModemEvent)
  case Reply(replyTo: R, result: Either[ModemError, Unit])

  /** An AT command sent for `replyTo` finished (for timing and tracing). */
  case CommandFinished(
      replyTo: R,
      cmd: AtCommand,
      sentAt: FiniteDuration,
      endedAt: FiniteDuration,
      result: Either[ModemError, Unit]
  )

  /** `about` is the caller the message concerns, if any, so it can be logged in
    * that caller's trace context.
    */
  case LogDebug(message: String, about: Option[R] = None)
  case LogError(message: String, about: Option[R] = None)
}
