package modem4s

import cats.Applicative

import scala.concurrent.duration.FiniteDuration

/** The context of whoever submitted an operation, captured in their fiber and
  * carried with the request, so work the modem's loop does on their behalf is
  * attributed to them.
  */
trait CallerTrace[F[_]] {

  /** One AT command sent for this caller has finished. */
  def commandFinished(
      command: String,
      sentAt: FiniteDuration,
      endedAt: FiniteDuration,
      result: Either[ModemError, Unit]
  ): F[Unit]

  /** Run `fa` (e.g. a log call) as if in the caller's context. */
  def within[A](fa: F[A]): F[A]
}

object CallerTrace {

  def noop[F[_]: Applicative]: CallerTrace[F] =
    new CallerTrace[F] {
      def commandFinished(
          command: String,
          sentAt: FiniteDuration,
          endedAt: FiniteDuration,
          result: Either[ModemError, Unit]
      ): F[Unit]                    = Applicative[F].unit
      def within[A](fa: F[A]): F[A] = fa
    }
}
