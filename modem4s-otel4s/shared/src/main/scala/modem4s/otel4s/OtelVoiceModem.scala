package modem4s.otel4s

import cats.effect.{Async, Resource}
import modem4s.{ModemInstrumentation, ModemTransport, VoiceModem}
import modem4s.config.ModemConfig
import modem4s.serial.SerialSettings
import org.typelevel.log4cats.LoggerFactory
import org.typelevel.otel4s.metrics.Meter
import org.typelevel.otel4s.trace.Tracer

/** A [[VoiceModem]] observed with OpenTelemetry: one span per operation
  * (`modem4s.answer`, …) with its AT commands as child spans, a span per
  * incoming call (exposed as [[ObservedVoiceModem.callSpan]]), and metrics. See
  * [[OtelModemInstrumentation]] for the details; dialled and caller-ID numbers
  * are never recorded.
  */
object OtelVoiceModem {

  /** An observed modem on a serial port: [[VoiceModem.apply]]. */
  def apply[F[_]: Async: LoggerFactory](
      serial: SerialSettings,
      config: ModemConfig,
      tracer: Tracer[F],
      meter: Meter[F]
  ): Resource[F, ObservedVoiceModem[F]] =
    observed(tracer, meter)(VoiceModem(serial, config, _))

  def fromTransport[F[_]: Async: LoggerFactory](
      transport: ModemTransport[F],
      config: ModemConfig,
      tracer: Tracer[F],
      meter: Meter[F]
  ): Resource[F, ObservedVoiceModem[F]] =
    observed(tracer, meter)(VoiceModem.fromTransport(transport, config, _))

  /** The operation spans come from wrapping the modem; the command spans from
    * its instrumentation, which parents each command on the span current when
    * the operation was submitted — so the two only nest when used together.
    */
  private[otel4s] def observed[F[_]: Async](tracer: Tracer[F], meter: Meter[F])(
      open: ModemInstrumentation[F] => Resource[F, VoiceModem[F]]
  ): Resource[F, ObservedVoiceModem[F]] =
    OtelModemInstrumentation
      .resource(tracer, meter)
      .flatMap(instrumentation =>
        open(instrumentation)
          .map(TracedVoiceModem(_, tracer, instrumentation.callSpan))
      )
}
