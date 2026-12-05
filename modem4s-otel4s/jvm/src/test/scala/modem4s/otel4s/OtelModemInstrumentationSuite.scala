package modem4s.otel4s

import cats.effect.IO
import cats.syntax.all.*
import io.opentelemetry.api.common.AttributeKey
import io.opentelemetry.api.trace.StatusCode
import io.opentelemetry.sdk.trace.data.SpanData
import modem4s.{ModemError, ModemEvent, ModemInstrumentation, ModemState}
import modem4s.model.{CallerIdInfo, CallerNumber, DtmfDigit}
import munit.CatsEffectSuite
import org.typelevel.otel4s.oteljava.testkit.OtelJavaTestkit
import org.typelevel.otel4s.trace.Tracer

import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*

class OtelModemInstrumentationSuite extends CatsEffectSuite {

  /** Run `f` against an in-memory SDK and return the finished spans. */
  private def traced(
      f: (Tracer[IO], ModemInstrumentation[IO]) => IO[Unit]
  ): IO[List[SpanData]] =
    OtelJavaTestkit.inMemory[IO]().use { kit =>
      for {
        tracer <- kit.tracerProvider.get("test")
        meter  <- kit.meterProvider.get("test")
        _      <- OtelModemInstrumentation
          .resource(tracer, meter)
          .use(f(tracer, _))
        spans <- kit.finishedSpans
      } yield spans
    }

  private def named(spans: List[SpanData], name: String): SpanData =
    spans.find(_.getName == name).getOrElse(fail(s"no span $name in $spans"))

  private def attr(span: SpanData, key: String): Option[String] =
    Option(span.getAttributes.get(AttributeKey.stringKey(key)))

  // ── Commands ────────────────────────────────────────────────────────────

  test("a command span is a child of the caller's span, with core timings") {
    traced { (tracer, instr) =>
      tracer
        .span("modem4s.answer")
        .surround(
          instr.caller.flatMap(
            _.commandFinished("AT+VLS=1", 1.second, 3.seconds, Right(()))
          )
        )
    }.map { spans =>
      val parent  = named(spans, "modem4s.answer")
      val command = named(spans, "modem4s.command AT+VLS")
      assertEquals(command.getParentSpanId, parent.getSpanId)
      assertEquals(command.getStartEpochNanos, 1.second.toNanos)
      assertEquals(command.getEndEpochNanos, 3.seconds.toNanos)
      assertEquals(attr(command, "modem.command.line"), Some("AT+VLS=1"))
      assertEquals(attr(command, "modem.result"), Some("ok"))
    }
  }

  test("a failed command span is an error, labelled with the domain error") {
    traced { (_, instr) =>
      instr.caller.flatMap(
        _.commandFinished(
          "ATA",
          0.seconds,
          5.seconds,
          Left(ModemError.CommandTimeout("ATA"))
        )
      )
    }.map { spans =>
      val command = named(spans, "modem4s.command ATA")
      assertEquals(command.getStatus.getStatusCode, StatusCode.ERROR)
      assertEquals(attr(command, "modem.result"), Some("CommandTimeout"))
    }
  }

  test("dialled numbers are never recorded") {
    traced { (_, instr) =>
      instr.caller.flatMap(
        _.commandFinished("ATD5551234;", 0.seconds, 1.second, Right(()))
      )
    }.map { spans =>
      val command = named(spans, "modem4s.command ATD")
      assert(
        !command.getAttributes.asMap.values.asScala
          .exists(_.toString.contains("555"))
      )
    }
  }

  // ── Calls ───────────────────────────────────────────────────────────────

  private def events(
      instr: ModemInstrumentation[IO],
      timeline: (Int, ModemEvent)*
  ): IO[Unit] =
    timeline.toList.traverse_ { case (s, e) => instr.event(e, s.seconds) }

  import ModemState.*

  test("an answered call is one span from first ring to idle") {
    traced { (_, instr) =>
      events(
        instr,
        10 -> ModemEvent.StateChanged(Idle, Ringing),
        10 -> ModemEvent.RingDetected,
        16 -> ModemEvent.RingDetected,
        20 -> ModemEvent.StateChanged(Ringing, OffHook),
        30 -> ModemEvent.RemoteHangup,
        31 -> ModemEvent.StateChanged(OffHook, Idle)
      )
    }.map { spans =>
      val call = named(spans, "modem4s.call")
      assertEquals(call.getStartEpochNanos, 10.seconds.toNanos)
      assertEquals(call.getEndEpochNanos, 31.seconds.toNanos)
      assertEquals(
        call.getEvents.asScala.map(_.getName).toList,
        List("ring", "ring", "answered", "remote-hangup")
      )
      assertEquals(attr(call, "modem.call.outcome"), Some("remote-hangup"))
      assertEquals(
        Option(
          call.getAttributes.get(AttributeKey.longKey("modem.call.rings"))
        ),
        Some(java.lang.Long.valueOf(2L))
      )
    }
  }

  test("a call that rings out is recorded as missed") {
    traced { (_, instr) =>
      events(
        instr,
        0  -> ModemEvent.StateChanged(Idle, Ringing),
        0  -> ModemEvent.RingDetected,
        11 -> ModemEvent.StateChanged(Ringing, Idle)
      )
    }.map(spans =>
      assertEquals(
        attr(named(spans, "modem4s.call"), "modem.call.outcome"),
        Some("missed")
      )
    )
  }

  test("caller-ID numbers are not recorded; DTMF digits are") {
    traced { (_, instr) =>
      events(
        instr,
        0 -> ModemEvent.RingDetected,
        1 -> ModemEvent.CallerIdReceived(
          CallerIdInfo(CallerNumber.Withheld, Some("Alice"))
        ),
        2 -> ModemEvent.StateChanged(Ringing, OffHook),
        3 -> ModemEvent.DtmfReceived(DtmfDigit.D5),
        4 -> ModemEvent.StateChanged(OffHook, Idle)
      )
    }.map { spans =>
      val recorded = named(spans, "modem4s.call").getEvents.asScala
        .flatMap(_.getAttributes.asMap.values.asScala.map(_.toString))
      assert(!recorded.exists(v => v.contains("555") || v.contains("Alice")))
      assert(recorded.contains("5"))
    }
  }

  test("a modem failure mid-call ends the call span") {
    traced { (_, instr) =>
      events(instr, 0 -> ModemEvent.RingDetected) >>
        instr.failed(ModemError.Closed)
    }.map(spans =>
      assertEquals(
        attr(named(spans, "modem4s.call"), "modem.call.outcome"),
        Some("modem-failed")
      )
    )
  }

  test("releasing the modem mid-call ends the call span") {
    traced((_, instr) => events(instr, 0 -> ModemEvent.RingDetected))
      .map(spans =>
        assertEquals(
          attr(named(spans, "modem4s.call"), "modem.call.outcome"),
          Some("modem-closed")
        )
      )
  }
}
