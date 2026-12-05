package modem4s.internal

import modem4s.ModemState

import scala.collection.immutable.Queue
import scala.concurrent.duration.*

/** Everything [[ModemCore]] needs to remember between inputs.
  *
  * @param pending
  *   the command awaiting its final response; at most one is ever in flight
  * @param waiting
  *   requests submitted while a command was pending, in arrival order
  * @param lastRing
  *   monotonic time of the most recent ring
  */
private[modem4s] final case class CoreModel[R](
    state: ModemState,
    pending: Option[CoreModel.Pending[R]],
    waiting: Queue[(Request, R)],
    lastRing: FiniteDuration
)

private[modem4s] object CoreModel {

  /** @param sentAt
    *   when the command was written, so its duration can be reported
    * @param andThen
    *   sent in order for the same caller once `cmd` succeeds, who is only
    *   answered after the last (e.g. ATH after leaving voice data); a failure
    *   drops the rest
    */
  final case class Pending[R](
      cmd: AtCommand,
      replyTo: R,
      sentAt: FiniteDuration,
      deadline: FiniteDuration,
      andThen: List[AtCommand] = Nil
  )

  def initial[R]: CoreModel[R] =
    CoreModel(ModemState.Idle, None, Queue.empty, Duration.Zero)
}
