package modem4s.otel4s

import cats.effect.IO
import io.opentelemetry.sdk.trace.data.SpanData
import modem4s.{FakeModem, ModemEvent, ModemState}
import modem4s.config.ModemConfig
import modem4s.model.PhoneNumber
import munit.CatsEffectSuite
import org.typelevel.log4cats.LoggerFactory
import org.typelevel.log4cats.noop.NoOpFactory
import org.typelevel.otel4s.oteljava.testkit.OtelJavaTestkit

import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*

class OtelVoiceModemSuite extends CatsEffectSuite {

  private given LoggerFactory[IO] = NoOpFactory[IO]

  private val number =
    PhoneNumber.from("5551234").getOrElse(fail("invalid test fixture"))

  private def eventually[A](fa: IO[A])(p: A => Boolean): IO[A] =
    (IO.sleep(10.millis) >> fa).iterateUntil(p).timeout(5.seconds)

  private def named(spans: List[SpanData], name: String): SpanData =
    spans.find(_.getName == name).getOrElse(fail(s"no span $name in $spans"))

  test("every AT command nests under its operation's span; numbers stay out") {
    OtelJavaTestkit.inMemory[IO]().use { kit =>
      for {
        tracer <- kit.tracerProvider.get("test")
        meter  <- kit.meterProvider.get("test")
        fake   <- FakeModem()
        _      <- OtelVoiceModem
          .fromTransport(fake, ModemConfig.default, tracer, meter)
          .use { m =>
            m.dial(number) >>
              fake.sendLine("RING") >>
              eventually(m.state)(_ == ModemState.Ringing) >>
              m.answer()
          }
        spans <- kit.finishedSpans
      } yield {
        // Setup commands share one trace, under the initialize span.
        val init  = named(spans, "modem4s.initialize")
        val reset = named(spans, "modem4s.command ATZ")
        assertEquals(reset.getParentSpanId, init.getSpanId)

        val answer = named(spans, "modem4s.answer")
        val vls    = named(spans, "modem4s.command AT+VLS")
        assertEquals(vls.getParentSpanId, answer.getSpanId)

        val dial = named(spans, "modem4s.dial")
        val atd  = named(spans, "modem4s.command ATD")
        assertEquals(atd.getParentSpanId, dial.getSpanId)
        val recorded = spans.flatMap(
          _.getAttributes.asMap.asScala.values.map(_.toString)
        )
        assert(!recorded.exists(_.contains("5551234")), recorded)
      }
    }
  }

  test("a span parented on callSpan at the ring joins the modem call's trace") {
    OtelJavaTestkit.inMemory[IO]().use { kit =>
      for {
        tracer <- kit.tracerProvider.get("test")
        meter  <- kit.meterProvider.get("test")
        fake   <- FakeModem()
        atRing <- OtelVoiceModem
          .fromTransport(fake, ModemConfig.default, tracer, meter)
          .use { m =>
            for {
              // Read as soon as the ring is seen, as an application would.
              // (This doesn't catch a ring published before its span exists:
              // the subscriber runs too late for that to show here.)
              ring <- m.events
                .collectFirst { case ModemEvent.RingDetected => () }
                .evalMap(_ => m.callSpan)
                .compile
                .lastOrError
                .start
              _      <- IO.sleep(50.millis) // let the subscriber start
              _      <- fake.sendLine("RING")
              parent <- ring.joinWithNever
              _      <- parent.fold(IO.unit)(p =>
                tracer.spanBuilder("app.call").withParent(p).build.use_
              )
              _ <- m.answer() >> m.hangup()
            } yield parent
          }
        spans <- kit.finishedSpans
      } yield {
        assert(atRing.isDefined, "no call span when the ring was published")
        val call = named(spans, "modem4s.call")
        val app  = named(spans, "app.call")
        assertEquals(app.getTraceId, call.getTraceId)
        assertEquals(app.getParentSpanId, call.getSpanId)
      }
    }
  }
}
