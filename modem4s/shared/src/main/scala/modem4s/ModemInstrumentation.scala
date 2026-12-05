package modem4s

import cats.Applicative

import scala.concurrent.duration.FiniteDuration

/** Hooks for observing the modem without tying modem4s to a telemetry library
  * (see modem4s-otel4s). Every hook is effectful and must be cheap: most run on
  * the modem's single loop. Times are wall-clock, since the epoch.
  */
trait ModemInstrumentation[F[_]] {

  /** Runs in the caller's fiber when an operation is submitted, so its trace
    * context can follow the request into the modem's loop.
    */
  def caller: F[CallerTrace[F]]

  /** Wraps the setup commands sent while the modem is opened, which no caller
    * operation covers, so they can be grouped (e.g. under one span). Must run
    * `fa` once and return its result.
    */
  def initializing[A](fa: F[A]): F[A]

  /** Every event the modem publishes (rings, state changes, DTMF…). */
  def event(event: ModemEvent, at: FiniteDuration): F[Unit]

  def audioReceived(bytes: Int): F[Unit]
  def audioSent(bytes: Int): F[Unit]

  /** A received audio chunk was dropped because nobody was reading it yet. */
  def audioDropped: F[Unit]

  /** The modem stopped working (e.g. unplugged); it must be reopened. */
  def failed(error: ModemError): F[Unit]
}

object ModemInstrumentation {

  def noop[F[_]: Applicative]: ModemInstrumentation[F] =
    new ModemInstrumentation[F] {
      private val unit: F[Unit]     = Applicative[F].unit
      def caller: F[CallerTrace[F]] = Applicative[F].pure(CallerTrace.noop[F])
      def initializing[A](fa: F[A]): F[A]                       = fa
      def event(event: ModemEvent, at: FiniteDuration): F[Unit] = unit
      def audioReceived(bytes: Int): F[Unit]                    = unit
      def audioSent(bytes: Int): F[Unit]                        = unit
      def audioDropped: F[Unit]                                 = unit
      def failed(error: ModemError): F[Unit]                    = unit
    }
}
