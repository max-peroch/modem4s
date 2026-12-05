package modem4s.otel4s

import modem4s.VoiceModem
import org.typelevel.otel4s.trace.SpanContext

/** A [[VoiceModem]] observed with OpenTelemetry (see [[OtelVoiceModem]]). */
trait ObservedVoiceModem[F[_]] extends VoiceModem[F] {

  /** The `modem4s.call` span of the incoming call in progress, from its first
    * ring until the modem is idle again, if any. An application parents its own
    * span for the call on it, so the whole call is one trace. It is set before
    * the ring is published to [[events]] subscribers.
    */
  def callSpan: F[Option[SpanContext]]
}
