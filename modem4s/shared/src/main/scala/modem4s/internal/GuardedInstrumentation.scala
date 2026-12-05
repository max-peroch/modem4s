package modem4s.internal

import cats.effect.{Ref, Sync}
import cats.syntax.all.*
import modem4s.{CallerTrace, ModemError, ModemEvent, ModemInstrumentation}
import org.typelevel.log4cats.Logger

import scala.concurrent.duration.FiniteDuration

/** Wraps user-supplied instrumentation so that a failing hook is logged and
  * ignored. Telemetry must never be able to fail a request or stop the modem's
  * loop, where most hooks run.
  */
private[internal] final class GuardedInstrumentation[F[_]: Sync](
    underlying: ModemInstrumentation[F],
    logger: Logger[F]
) extends ModemInstrumentation[F] {

  private def safe(hook: String)(fa: F[Unit]): F[Unit] =
    fa.handleErrorWith(e =>
      logger.warn(
        s"modem.instrumentation-failed hook=$hook error=${e.getMessage}"
      )
    )

  def caller: F[CallerTrace[F]] =
    underlying.caller
      .map(guarded)
      .handleErrorWith(e =>
        logger
          .warn(
            s"modem.instrumentation-failed hook=caller error=${e.getMessage}"
          )
          .as(CallerTrace.noop[F])
      )

  private def guarded(trace: CallerTrace[F]): CallerTrace[F] =
    new CallerTrace[F] {
      def commandFinished(
          command: String,
          sentAt: FiniteDuration,
          endedAt: FiniteDuration,
          result: Either[ModemError, Unit]
      ): F[Unit] =
        safe("commandFinished")(
          trace.commandFinished(command, sentAt, endedAt, result)
        )

      // Only entering the caller's context is guarded: if that fails, `fa`
      // still runs, without it. `fa`'s own failure is the caller's business.
      def within[A](fa: F[A]): F[A] =
        trace.within(Sync[F].unit).attempt.flatMap {
          case Right(_) => trace.within(fa)
          case Left(e)  =>
            logger.warn(
              s"modem.instrumentation-failed hook=within error=${e.getMessage}"
            ) >> fa
        }
    }

  /** A failing hook never fails the setup: if it fails before running `fa`,
    * `fa` runs unwrapped; if it fails after, `fa`'s own result is kept.
    */
  def initializing[A](fa: F[A]): F[A] =
    Ref.of[F, Option[Either[Throwable, A]]](None).flatMap { ran =>
      underlying
        .initializing(fa.attempt.flatTap(r => ran.set(Some(r))).rethrow)
        .attempt
        .flatMap { hooked =>
          ran.get.flatMap {
            case Some(result) =>
              warnIfHookFailed(hooked, result) >> result.liftTo[F]
            case None =>
              logger.warn(
                s"modem.instrumentation-failed hook=initializing error=${hooked.fold(_.getMessage, _ => "fa not run")}"
              ) >> fa
          }
        }
    }

  private def warnIfHookFailed[A](
      hooked: Either[Throwable, A],
      result: Either[Throwable, A]
  ): F[Unit] =
    (hooked, result) match {
      case (Left(e), Right(_)) =>
        logger.warn(
          s"modem.instrumentation-failed hook=initializing error=${e.getMessage}"
        )
      case _ => Sync[F].unit
    }

  def event(event: ModemEvent, at: FiniteDuration): F[Unit] =
    safe("event")(underlying.event(event, at))

  def audioReceived(bytes: Int): F[Unit] =
    safe("audioReceived")(underlying.audioReceived(bytes))

  def audioSent(bytes: Int): F[Unit] =
    safe("audioSent")(underlying.audioSent(bytes))

  def audioDropped: F[Unit] = safe("audioDropped")(underlying.audioDropped)

  def failed(error: ModemError): F[Unit] =
    safe("failed")(underlying.failed(error))
}
