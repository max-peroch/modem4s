package modem4s.internal

import cats.effect.{Ref, SyncIO}
import modem4s.{CallerTrace, ModemError, ModemEvent, ModemInstrumentation}
import munit.FunSuite
import org.typelevel.log4cats.noop.NoOpLogger

import scala.concurrent.duration.*

class GuardedInstrumentationSuite extends FunSuite {

  private val boom = new RuntimeException("exporter down")

  private val throwingTrace: CallerTrace[SyncIO] = new CallerTrace[SyncIO] {
    def commandFinished(
        command: String,
        sentAt: FiniteDuration,
        endedAt: FiniteDuration,
        result: Either[ModemError, Unit]
    ): SyncIO[Unit]                         = SyncIO.raiseError(boom)
    def within[A](fa: SyncIO[A]): SyncIO[A] = SyncIO.raiseError(boom)
  }

  private def throwing(callerHook: SyncIO[CallerTrace[SyncIO]]) =
    new ModemInstrumentation[SyncIO] {
      def caller: SyncIO[CallerTrace[SyncIO]]       = callerHook
      def initializing[A](fa: SyncIO[A]): SyncIO[A] = SyncIO.raiseError(boom)
      def event(event: ModemEvent, at: FiniteDuration): SyncIO[Unit] =
        SyncIO.raiseError(boom)
      def audioReceived(bytes: Int): SyncIO[Unit] = SyncIO.raiseError(boom)
      def audioSent(bytes: Int): SyncIO[Unit]     = SyncIO.raiseError(boom)
      def audioDropped: SyncIO[Unit]              = SyncIO.raiseError(boom)
      def failed(error: ModemError): SyncIO[Unit] = SyncIO.raiseError(boom)
    }

  private def guard(i: ModemInstrumentation[SyncIO]) =
    new GuardedInstrumentation[SyncIO](i, NoOpLogger[SyncIO])

  test("a failing hook is swallowed, not raised") {
    val g = guard(throwing(SyncIO.pure(throwingTrace)))
    g.event(ModemEvent.RingDetected, 1.second).unsafeRunSync()
    g.audioReceived(10).unsafeRunSync()
    g.audioSent(10).unsafeRunSync()
    g.audioDropped.unsafeRunSync()
    g.failed(ModemError.Closed).unsafeRunSync()
    g.caller
      .flatMap(_.commandFinished("ATZ", 0.seconds, 1.second, Right(())))
      .unsafeRunSync()
  }

  test("a failing caller hook still gives a usable trace") {
    val g = guard(throwing(SyncIO.raiseError(boom)))
    assertEquals(
      g.caller.flatMap(_.within(SyncIO.pure(42))).unsafeRunSync(),
      42
    )
  }

  test("if entering the caller's context fails, the work still runs") {
    val g = guard(throwing(SyncIO.pure(throwingTrace)))
    assertEquals(
      g.caller.flatMap(_.within(SyncIO.pure(42))).unsafeRunSync(),
      42
    )
  }

  test("the work's own failure is not swallowed") {
    val g      = guard(ModemInstrumentation.noop[SyncIO])
    val failed = new RuntimeException("work failed")
    val result = g.caller
      .flatMap(_.within(SyncIO.raiseError[Int](failed)))
      .attempt
      .unsafeRunSync()
    assertEquals(result, Left(failed))
  }

  test("if the setup hook fails before running it, the setup still runs once") {
    val g   = guard(throwing(SyncIO.pure(throwingTrace)))
    val run = for {
      count  <- Ref.of[SyncIO, Int](0)
      result <- g.initializing(count.update(_ + 1).as(42))
      runs   <- count.get
    } yield (result, runs)
    assertEquals(run.unsafeRunSync(), (42, 1))
  }

  test("if the setup hook fails after running it, the setup's result is kept") {
    val failsAfter = new ModemInstrumentation[SyncIO] {
      export noop.{caller, event, audioReceived, audioSent, audioDropped}
      export noop.failed
      def initializing[A](fa: SyncIO[A]): SyncIO[A] =
        fa >> SyncIO.raiseError(boom)
    }
    val run = for {
      count  <- Ref.of[SyncIO, Int](0)
      result <- guard(failsAfter).initializing(count.update(_ + 1).as(42))
      runs   <- count.get
    } yield (result, runs)
    assertEquals(run.unsafeRunSync(), (42, 1))
  }

  test("the setup's own failure is not swallowed") {
    val g      = guard(ModemInstrumentation.noop[SyncIO])
    val failed = new RuntimeException("setup failed")
    assertEquals(
      g.initializing(SyncIO.raiseError[Int](failed)).attempt.unsafeRunSync(),
      Left(failed)
    )
  }

  private val noop = ModemInstrumentation.noop[SyncIO]
}
