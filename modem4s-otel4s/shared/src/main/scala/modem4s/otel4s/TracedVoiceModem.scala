package modem4s.otel4s

import cats.effect.{MonadCancelThrow, Resource}
import fs2.{Pipe, Stream}
import modem4s.{ModemEvent, ModemState, VoiceModem}
import modem4s.model.{DtmfDigit, Frequency, PhoneNumber, ToneDuration}
import org.typelevel.otel4s.Attribute
import org.typelevel.otel4s.trace.{SpanContext, Tracer}

/** One span per operation; see [[OtelVoiceModem]]. */
private[otel4s] final class TracedVoiceModem[F[_]: MonadCancelThrow](
    underlying: VoiceModem[F],
    tracer: Tracer[F],
    val callSpan: F[Option[SpanContext]]
) extends ObservedVoiceModem[F] {
  import Frequency.*

  def state: F[ModemState]          = underlying.state
  def events: Stream[F, ModemEvent] = underlying.events

  def answer(): F[Unit] =
    tracer.span("modem4s.answer").surround(underlying.answer())

  def hangup(): F[Unit] =
    tracer.span("modem4s.hangup").surround(underlying.hangup())

  def dial(number: PhoneNumber): F[Unit] =
    // Never record the dialled number.
    tracer.span("modem4s.dial").surround(underlying.dial(number))

  def receiveAudio(): Resource[F, Stream[F, Byte]] =
    tracer
      .span("modem4s.receiveAudio")
      .resource
      // Run the session's own commands inside this span, so they nest
      .flatMap(res => underlying.receiveAudio().mapK(res.trace))

  def transmitAudio(): Resource[F, Pipe[F, Byte, Unit]] =
    tracer
      .span("modem4s.transmitAudio")
      .resource
      // Run the session's own commands inside this span, so they nest
      .flatMap(res => underlying.transmitAudio().mapK(res.trace))

  def duplexAudio(): Resource[F, (Stream[F, Byte], Pipe[F, Byte, Unit])] =
    tracer
      .span("modem4s.duplexAudio")
      .resource
      // Run the session's own commands inside this span, so they nest
      .flatMap(res => underlying.duplexAudio().mapK(res.trace))

  def halfDuplexAudio(): Resource[F, (Stream[F, Byte], Pipe[F, Byte, Unit])] =
    tracer
      .span("modem4s.halfDuplexAudio")
      .resource
      // Run the session's own commands inside this span, so they nest
      .flatMap(res => underlying.halfDuplexAudio().mapK(res.trace))

  def sendDtmf(digit: DtmfDigit): F[Unit] =
    tracer
      .spanBuilder("modem4s.sendDtmf")
      .addAttribute(Attribute("telephony.dtmf.digit", digit.code.toString))
      .build
      .surround(underlying.sendDtmf(digit))

  def sendTone(
      freq1: Frequency,
      freq2: Option[Frequency],
      duration: ToneDuration
  ): F[Unit] =
    tracer
      .spanBuilder("modem4s.sendTone")
      .addAttribute(Attribute("telephony.tone.freq1_hz", freq1.hz.toLong))
      .build
      .surround(underlying.sendTone(freq1, freq2, duration))
}

private[otel4s] object TracedVoiceModem {
  def apply[F[_]: MonadCancelThrow](
      underlying: VoiceModem[F],
      tracer: Tracer[F],
      callSpan: F[Option[SpanContext]]
  ): ObservedVoiceModem[F] = new TracedVoiceModem(underlying, tracer, callSpan)
}
