package modem4s.internal

import modem4s.config.TurnTaking

import scala.concurrent.duration.*

/** Whose turn it is in half-duplex audio, as a pure transition: the modem
  * listens to the far end until the audio to send is speech for `onset`, then
  * talks until it has been quiet for `hold`.
  */
private[modem4s] object TurnMachine {

  enum Phase {

    /** Listening to the far end; `loud` is how much consecutive speech has been
      * heard in the audio to send.
      */
    case Listening(loud: FiniteDuration)

    /** Talking to the far end; `quiet` is how long the audio has been quiet. */
    case Talking(quiet: FiniteDuration)
  }

  /** A change of direction for the shell to carry out. */
  enum Turn {
    case Talk, Listen
  }

  /** A piece of the audio to send: whether it is speech, and how long it plays
    * (or how long nothing arrived).
    */
  final case class Frame(loud: Boolean, length: FiniteDuration)

  val start: Phase = Phase.Listening(Duration.Zero)

  def step(
      settings: TurnTaking,
      phase: Phase,
      frame: Frame
  ): (Phase, Option[Turn]) =
    phase match {
      case Phase.Listening(_) if !frame.loud =>
        (start, None)
      case Phase.Listening(loud) =>
        val heard = loud + frame.length
        if heard >= settings.onset.value then
          (Phase.Talking(Duration.Zero), Some(Turn.Talk))
        else (Phase.Listening(heard), None)
      case Phase.Talking(_) if frame.loud =>
        (Phase.Talking(Duration.Zero), None)
      case Phase.Talking(quiet) =>
        val silent = quiet + frame.length
        if silent >= settings.hold.value then (start, Some(Turn.Listen))
        else (Phase.Talking(silent), None)
    }
}
