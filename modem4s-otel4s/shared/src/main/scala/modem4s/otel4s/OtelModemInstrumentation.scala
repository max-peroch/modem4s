package modem4s.otel4s

import cats.effect.{Ref, Resource, Temporal}
import cats.syntax.all.*
import modem4s.*
import org.typelevel.otel4s.Attribute
import org.typelevel.otel4s.metrics.{Counter, Gauge, Histogram, Meter}
import org.typelevel.otel4s.trace.{Span, SpanContext, StatusCode, Tracer}

import scala.concurrent.duration.*

/** [[ModemInstrumentation]] for OpenTelemetry.
  *
  * Traces:
  *   - `modem4s.command <AT>` — one span per AT command, a child of whatever
  *     span was current when the operation was submitted (e.g. `modem4s.answer`
  *     → `modem4s.command AT+VLS`), with the command's real start and end times
  *     as recorded by the modem's core.
  *   - `modem4s.initialize` — the setup sent when the modem is opened, parent
  *     of its commands.
  *   - `modem4s.call` — one root span per incoming call, from the first ring
  *     until the modem is idle again, with `ring`, `caller-id`, `answered`,
  *     `dtmf` and `remote-hangup` events and the call's outcome.
  *
  * Metrics: `modem.command.duration`, `modem.command.failures`, `modem.calls`,
  * `modem.call.time_to_answer`, `modem.audio.bytes`,
  * `modem.audio.dropped_chunks`, `modem.failures`, and a `modem.state` gauge (1
  * for the current state, 0 for the one it left).
  *
  * Privacy: dialled numbers and caller-ID numbers are never recorded.
  */
private[otel4s] object OtelModemInstrumentation {

  /** For a modem opened within this resource: releasing it ends any call still
    * in progress (outcome `modem-closed`), so a modem closed mid-call — e.g. a
    * restart after a command timeout — still records that call.
    */
  def resource[F[_]: Temporal](
      tracer: Tracer[F],
      meter: Meter[F]
  ): Resource[F, Instrumentation[F]] =
    Resource.make(create(tracer, meter))(_.closed)

  private def create[F[_]: Temporal](
      tracer: Tracer[F],
      meter: Meter[F]
  ): F[Instrumentation[F]] =
    for {
      commandDuration <- meter
        .histogram[Double]("modem.command.duration")
        .withUnit("ms")
        .withDescription("AT command round trip, by command and result")
        .create
      commandFailures <- meter
        .counter[Long]("modem.command.failures")
        .withDescription("AT commands that failed, by command and reason")
        .create
      calls <- meter
        .counter[Long]("modem.calls")
        .withDescription("Incoming calls, by outcome")
        .create
      timeToAnswer <- meter
        .histogram[Double]("modem.call.time_to_answer")
        .withUnit("ms")
        .withDescription("From the first ring to off-hook")
        .create
      audioBytes <- meter
        .counter[Long]("modem.audio.bytes")
        .withUnit("By")
        .withDescription("Voice data through the modem, by direction")
        .create
      audioDropped <- meter
        .counter[Long]("modem.audio.dropped_chunks")
        .withDescription("Received audio dropped because nobody read it")
        .create
      failures <- meter
        .counter[Long]("modem.failures")
        .withDescription("Times the modem stopped working, by error")
        .create
      state <- meter
        .gauge[Long]("modem.state")
        .withDescription("1 for the modem's current state, 0 otherwise")
        .create
      call <- Ref.of[F, Option[ActiveCall[F]]](None)
    } yield new Instrumentation(
      tracer,
      Instruments(
        commandDuration,
        commandFailures,
        calls,
        timeToAnswer,
        audioBytes,
        audioDropped,
        failures,
        state
      ),
      call
    )

  private final case class Instruments[F[_]](
      commandDuration: Histogram[F, Double],
      commandFailures: Counter[F, Long],
      calls: Counter[F, Long],
      timeToAnswer: Histogram[F, Double],
      audioBytes: Counter[F, Long],
      audioDropped: Counter[F, Long],
      failures: Counter[F, Long],
      state: Gauge[F, Long]
  )

  private final case class ActiveCall[F[_]](
      span: Span[F],
      startedAt: FiniteDuration,
      rings: Int,
      answeredAt: Option[FiniteDuration],
      remoteHangup: Boolean
  )

  final class Instrumentation[
      F[_]: Temporal
  ] private[OtelModemInstrumentation] (
      tracer: Tracer[F],
      metrics: Instruments[F],
      call: Ref[F, Option[ActiveCall[F]]]
  ) extends ModemInstrumentation[F] {

    private val unit: F[Unit] = Temporal[F].unit

    /** The `modem4s.call` span in progress; see [[ObservedVoiceModem]]. */
    def callSpan: F[Option[SpanContext]] = call.get.map(_.map(_.span.context))

    def caller: F[CallerTrace[F]] =
      tracer.currentSpanContext.map(new Caller(_))

    // ── Commands ───────────────────────────────────────────────────────────

    private final class Caller(parent: Option[SpanContext])
        extends CallerTrace[F] {

      def commandFinished(
          command: String,
          sentAt: FiniteDuration,
          endedAt: FiniteDuration,
          result: Either[ModemError, Unit]
      ): F[Unit] = {
        val name  = commandName(command)
        val attrs = List(
          Attribute("modem.command", name),
          Attribute("modem.result", result.fold(errorKind, _ => "ok"))
        )
        val builder = tracer
          .spanBuilder(s"modem4s.command $name")
          .addAttributes(
            Attribute("modem.command.line", redacted(command)) :: attrs
          )
          .withStartTimestamp(sentAt)
        val span = parent.fold(builder.root)(builder.withParent)

        span.build.startUnmanaged.flatMap { s =>
          result.fold(
            e =>
              s.recordException(e) >> s
                .setStatus(StatusCode.Error, e.getMessage),
            _ => unit
          ) >> s.end(endedAt)
        } >>
          metrics.commandDuration.record(
            (endedAt - sentAt).toMicros / 1000.0,
            attrs
          ) >>
          metrics.commandFailures.inc(attrs).whenA(result.isLeft)
      }

      def within[A](fa: F[A]): F[A] =
        parent.fold(fa)(tracer.childScope(_)(fa))
    }

    /** One span for the setup, so its commands share a trace. */
    def initializing[A](fa: F[A]): F[A] =
      tracer.span("modem4s.initialize").surround(fa)

    // ── Calls and state ────────────────────────────────────────────────────

    def event(event: ModemEvent, at: FiniteDuration): F[Unit] =
      event match {
        case ModemEvent.StateChanged(from, to) =>
          recordState(from, to) >> onStateChanged(to, at)
        case ModemEvent.RingDetected           => onRing(at)
        case ModemEvent.CallerIdReceived(info) =>
          onCall(
            _.span.addEvent(
              "caller-id",
              at,
              Attribute("modem.caller_id.named", info.name.isDefined)
            )
          )
        case ModemEvent.DtmfReceived(digit) =>
          onCall(
            _.span.addEvent(
              "dtmf",
              at,
              Attribute("telephony.dtmf.digit", digit.code.toString)
            )
          )
        case ModemEvent.RemoteHangup =>
          call.update(_.map(_.copy(remoteHangup = true))) >>
            onCall(_.span.addEvent("remote-hangup", at))
        case other => onCall(_.span.addEvent(other.productPrefix, at))
      }

    private def recordState(from: ModemState, to: ModemState): F[Unit] =
      metrics.state.record(0L, Attribute("modem.state", from.productPrefix)) >>
        metrics.state.record(1L, Attribute("modem.state", to.productPrefix))

    private def onRing(at: FiniteDuration): F[Unit] =
      call.get.flatMap {
        case Some(active) =>
          call.set(Some(active.copy(rings = active.rings + 1))) >>
            active.span.addEvent("ring", at)
        case None =>
          tracer
            .spanBuilder("modem4s.call")
            .root
            .withStartTimestamp(at)
            .build
            .startUnmanaged
            .flatMap { span =>
              call.set(
                Some(ActiveCall(span, at, 1, None, remoteHangup = false))
              ) >>
                span.addEvent("ring", at)
            }
      }

    private def onStateChanged(to: ModemState, at: FiniteDuration): F[Unit] =
      to match {
        case ModemState.OffHook =>
          call.get.flatMap(
            _.filter(_.answeredAt.isEmpty).traverse_ { active =>
              call.set(Some(active.copy(answeredAt = Some(at)))) >>
                active.span.addEvent("answered", at) >>
                metrics.timeToAnswer.record(
                  (at - active.startedAt).toMillis.toDouble
                )
            }
          )
        case ModemState.Idle =>
          call.getAndSet(None).flatMap(_.traverse_(endCall(_, at, outcome(_))))
        case _ => unit
      }

    private def outcome(active: ActiveCall[F]): String =
      active.answeredAt match {
        case None                           => "missed"
        case Some(_) if active.remoteHangup => "remote-hangup"
        case Some(_)                        => "local-hangup"
      }

    private def endCall(
        active: ActiveCall[F],
        at: FiniteDuration,
        outcomeOf: ActiveCall[F] => String
    ): F[Unit] = {
      val result = outcomeOf(active)
      active.span.addAttributes(
        Attribute("modem.call.rings", active.rings.toLong),
        Attribute("modem.call.outcome", result)
      ) >>
        active.span.end(at) >>
        metrics.calls.inc(Attribute("modem.call.outcome", result))
    }

    private def onCall(f: ActiveCall[F] => F[Unit]): F[Unit] =
      call.get.flatMap(_.traverse_(f))

    // ── Audio and failures ─────────────────────────────────────────────────

    def audioReceived(bytes: Int): F[Unit] =
      metrics.audioBytes.add(
        bytes.toLong,
        Attribute("modem.audio.direction", "received")
      )

    def audioSent(bytes: Int): F[Unit] =
      metrics.audioBytes.add(
        bytes.toLong,
        Attribute("modem.audio.direction", "sent")
      )

    def audioDropped: F[Unit] = metrics.audioDropped.inc()

    /** A modem that stops mid-call also ends that call's span. */
    def failed(error: ModemError): F[Unit] =
      metrics.failures.inc(Attribute("modem.error", error.productPrefix)) >>
        endActiveCall("modem-failed")

    /** The modem was released: a call still in progress ends here. */
    def closed: F[Unit] = endActiveCall("modem-closed")

    private def endActiveCall(outcome: String): F[Unit] =
      call
        .getAndSet(None)
        .flatMap(
          _.traverse_(active =>
            Temporal[F].realTime.flatMap(endCall(active, _, _ => outcome))
          )
        )
  }

  /** `AT+VSM=129,8000` → `AT+VSM`: low-cardinality names for metrics. */
  private def commandName(command: String): String =
    if command.startsWith("ATD") then "ATD"
    else command.takeWhile(c => c != '=' && c != '?')

  /** Never record a dialled number. */
  private def redacted(command: String): String =
    if command.startsWith("ATD") then "ATD…" else command

  private def errorKind(e: ModemError): String = e.productPrefix
}
