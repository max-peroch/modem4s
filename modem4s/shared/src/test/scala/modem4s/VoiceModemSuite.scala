package modem4s

import cats.effect.{IO, Resource}
import cats.effect.testkit.TestControl
import cats.syntax.all.*
import fs2.{Chunk, Pipe, Stream}
import modem4s.config.{ModemConfig, VoiceSamplingMethod}
import modem4s.model.DtmfDigit
import munit.CatsEffectSuite
import org.typelevel.log4cats.LoggerFactory
import org.typelevel.log4cats.noop.NoOpFactory

import scala.concurrent.duration.*

/** The shell (request/reply, voice sessions, failure and release) over a
  * [[FakeModem]], in virtual time.
  */
class VoiceModemSuite extends CatsEffectSuite {

  private given LoggerFactory[IO] = NoOpFactory[IO]

  private val setup = Vector(
    "ATZ",
    "AT+FCLASS=8",
    "AT+VSM=129,8000",
    "AT+VGT=128",
    "AT+VGR=128",
    "AT+VGM=128",
    "AT+VGS=128",
    "AT+VCID=1",
    "AT+VIT=100"
  )

  private def modem(fake: FakeModem): Resource[IO, VoiceModem[IO]] =
    VoiceModem.fromTransport(
      fake,
      ModemConfig.default,
      ModemInstrumentation.noop[IO]
    )

  /** Run `test` in virtual time, so setup delays and timeouts cost nothing and
    * a hang fails instead of blocking the suite.
    */
  private def virtual[A](test: IO[A]): IO[A] = TestControl.executeEmbed(test)

  private def eventually[A](fa: IO[A])(p: A => Boolean): IO[A] =
    (IO.sleep(10.millis) >> fa).iterateUntil(p).timeout(5.seconds)

  private def ringAndAnswer(fake: FakeModem, m: VoiceModem[IO]): IO[Unit] =
    fake.sendLine("RING") >>
      eventually(m.state)(_ == ModemState.Ringing) >>
      m.answer()

  test("setup sends the configured commands in order, leaving the modem idle") {
    virtual {
      FakeModem().flatMap(fake =>
        modem(fake).use(m => (fake.commands, m.state).tupled)
      )
    }.map { (commands, state) =>
      assertEquals(commands, setup)
      assertEquals(state, ModemState.Idle)
    }
  }

  test("a rejected setup command fails with InitializationFailed") {
    val rejectCallerId: String => String =
      cmd => if cmd == "AT+VCID=1" then "ERROR" else "OK"
    virtual {
      FakeModem(rejectCallerId).flatMap(modem(_).use_.attempt)
    }.map { result =>
      assertEquals(
        result,
        Left(
          ModemError.InitializationFailed(
            "AT+VCID=1",
            ModemError.ProtocolError("AT+VCID=1", FailureCode.Error)
          )
        )
      )
    }
  }

  test("a ring moves to Ringing, and answering selects the line") {
    virtual {
      FakeModem().flatMap(fake =>
        modem(fake).use(m =>
          ringAndAnswer(fake, m) >> (fake.commands, m.state).tupled
        )
      )
    }.map { (commands, state) =>
      assertEquals(commands.last, "AT+VLS=1")
      assertEquals(state, ModemState.OffHook)
    }
  }

  test("answering while idle fails with IllegalTransition") {
    virtual {
      FakeModem().flatMap(modem(_).use(_.answer().attempt))
    }.map { result =>
      assertEquals(
        result,
        Left(ModemError.IllegalTransition(ModemState.Idle, Operation.Answer))
      )
    }
  }

  test(
    "duplex audio flows both ways; closing it leaves voice data and hangs up"
  ) {
    val fromModem = List[Byte](1, 2, 0x10, 3)
    val toModem   = List[Byte](4, 0x10, 5)
    virtual {
      FakeModem().flatMap(fake =>
        modem(fake).use { m =>
          for {
            _     <- ringAndAnswer(fake, m)
            heard <- m.duplexAudio().use { (rx, tx) =>
              for {
                // A 0x10 audio byte arrives escaped as DLE DLE.
                _     <- fake.sendBytes(1, 2, 0x10, 0x10, 3)
                heard <- rx.take(fromModem.size.toLong).compile.toList
                _     <- Stream.emits(toModem).through(tx).compile.drain
                _     <- eventually(fake.audio)(_.size == toModem.size)
              } yield heard
            }
            sent     <- fake.audio
            commands <- fake.commands
            state    <- m.state
          } yield (heard, sent, commands, state)
        }
      )
    }.map { (heard, sent, commands, state) =>
      assertEquals(heard, fromModem)
      assertEquals(sent.toList, toModem)
      assertEquals(commands.takeRight(2), Vector("AT+VTR", "ATH"))
      assertEquals(state, ModemState.Idle)
    }
  }

  test(
    "DTMF during duplex audio is an 8-bit tone between two halves of one session"
  ) {
    virtual {
      FakeModem().flatMap(fake =>
        modem(fake).use { m =>
          ringAndAnswer(fake, m) >>
            m.duplexAudio().use { (rx, tx) =>
              for {
                _ <- m.sendDtmf(DtmfDigit.D6)
                // The modem's last audio before its OK (1 2 3 4, see
                // FakeModem), then audio after the resume, on the same stream.
                _     <- fake.sendBytes(5, 6)
                heard <- rx.take(6).compile.toList
                _    <- Stream.emits(List[Byte](7, 8)).through(tx).compile.drain
                sent <- eventually(fake.audio)(
                  _.takeRight(2) == Vector[Byte](7, 8)
                )
                commands <- fake.commands
              } yield (heard, sent, commands)
            }
        }
      )
    }.map { (heard, sent, commands) =>
      assertEquals(heard, List[Byte](1, 2, 3, 4, 5, 6))
      assertEquals(
        commands.takeRight(5),
        Vector(
          "AT+VTR",
          "AT+VSM=128,8000",
          "AT+VTX",
          "AT+VSM=129,8000",
          "AT+VTR"
        )
      )
      // 0.3 s of silence, the tone, 0.3 s of silence (a tone byte may be an
      // escaped 0x10, so only a lower bound), then the resumed session's audio.
      assert(sent.size >= 16800 + 2, sent.size)
      assert(sent.take(2400).forall(_ == 0x80.toByte))
      assert(sent.slice(2400, 14400).exists(_ != 0x80.toByte))
      assertEquals(sent.takeRight(2), Vector[Byte](7, 8))
    }
  }

  test("the tone is written at the pace it plays, not all at once") {
    virtual {
      FakeModem().flatMap(fake =>
        modem(fake).use { m =>
          ringAndAnswer(fake, m) >>
            IO.monotonic.flatMap(start =>
              m.sendDtmf(DtmfDigit.D6) >> IO.monotonic.map(_ - start)
            )
        }
      )
    }.map(took => assert(took >= 2.seconds, took))
  }

  test("only one receiving session can be open; the first keeps its audio") {
    virtual {
      FakeModem().flatMap(fake =>
        modem(fake).use { m =>
          ringAndAnswer(fake, m) >>
            m.duplexAudio().use { (rx, _) =>
              for {
                second <- m.receiveAudio().use_.attempt
                _      <- fake.sendBytes(7, 8)
                heard  <- rx.take(2).compile.toList
              } yield (second, heard)
            }
        }
      )
    }.map { (second, heard) =>
      assertEquals(second, Left(ModemError.AudioSessionBusy))
      assertEquals(heard, List[Byte](7, 8))
    }
  }

  test(
    "an overflowing receive sink keeps the newest audio, counting each drop once"
  ) {
    val capacity = internal.ModemLoop.audioSinkCapacity
    val overflow = 5
    // One byte per chunk, never DLE, so each is one audio frame.
    val sent = Vector.tabulate(capacity + overflow)(i => (0x20 + i % 64).toByte)

    virtual {
      for {
        fake    <- FakeModem()
        dropped <- IO.ref(0)
        counting = new ModemInstrumentation[IO] {
          private val noop = ModemInstrumentation.noop[IO]
          export noop.{caller, initializing, event, audioReceived, audioSent}
          export noop.failed
          def audioDropped: IO[Unit] = dropped.update(_ + 1)
        }
        result <- VoiceModem
          .fromTransport(fake, ModemConfig.default, counting)
          .use { m =>
            ringAndAnswer(fake, m) >>
              m.receiveAudio().use { rx =>
                for {
                  _     <- sent.traverse_(b => fake.sendBytes(b))
                  drops <- eventually(dropped.get)(_ == overflow)
                  heard <- rx.take(capacity.toLong).compile.toVector
                } yield (drops, heard)
              }
          }
      } yield result
    }.map { (drops, heard) =>
      assertEquals(drops, overflow)
      assertEquals(heard, sent.takeRight(capacity))
    }
  }

  test("hanging up during a session ends its audio stream, then the call") {
    virtual {
      FakeModem().flatMap(fake =>
        modem(fake).use { m =>
          for {
            _ <- ringAndAnswer(fake, m)
            _ <- m.receiveAudio().use { rx =>
              // The modem ends voice data with a bare OK: rx must still end.
              m.hangup() >> rx.compile.drain.timeout(1.second)
            }
            commands <- fake.commands
            state    <- m.state
          } yield (commands, state)
        }
      )
    }.map { (commands, state) =>
      assertEquals(commands.takeRight(2), Vector("AT+VRX", "ATH"))
      assertEquals(state, ModemState.Idle)
    }
  }

  test("an unplugged modem fails its state, its events and its operations") {
    val gone =
      ModemError.PortFailed(FakeModem.Unplugged)
    virtual {
      FakeModem().flatMap(fake =>
        modem(fake).use { m =>
          m.events.compile.drain.attempt.background.use { events =>
            for {
              _      <- fake.unplug
              state  <- eventually(m.state)(_ != ModemState.Idle)
              answer <- m.answer().attempt
              ended  <- events.flatMap(_.embedNever)
            } yield (state, answer, ended)
          }
        }
      )
    }.map { (state, answer, ended) =>
      assertEquals(state, ModemState.Failed(gone))
      assertEquals(answer, Left(gone))
      assertEquals(ended, Left(gone))
    }
  }

  test("releasing the modem mid-call hangs up") {
    virtual {
      FakeModem().flatMap(fake =>
        modem(fake).use(ringAndAnswer(fake, _)) >> fake.commands
      )
    }.map(commands =>
      assertEquals(commands.takeRight(2), Vector("AT+VLS=1", "ATH"))
    )
  }

  test("releasing an idle or ringing modem sends nothing more") {
    virtual {
      for {
        idle    <- FakeModem()
        _       <- modem(idle).use_
        ringing <- FakeModem()
        _       <- modem(ringing).use(m =>
          ringing.sendLine("RING") >>
            eventually(m.state)(_ == ModemState.Ringing)
        )
        idleCommands    <- idle.commands
        ringingCommands <- ringing.commands
      } yield (idleCommands, ringingCommands)
    }.map { (idleCommands, ringingCommands) =>
      assertEquals(idleCommands, setup)
      assertEquals(ringingCommands, setup)
    }
  }

  test("a hangup refused on release does not fail the release") {
    val refuseHangup: String => String =
      cmd => if cmd == "ATH" then "ERROR" else "OK"
    virtual {
      FakeModem(refuseHangup).flatMap(fake =>
        modem(fake).use(ringAndAnswer(fake, _)).attempt
      )
    }.map(result => assertEquals(result, Right(())))
  }

  test("operations after release fail with Closed instead of waiting") {
    virtual {
      FakeModem().flatMap(fake =>
        modem(fake).use(IO.pure).flatMap(_.hangup().attempt)
      )
    }.map(result => assertEquals(result, Left(ModemError.Closed)))
  }

  // 20 ms of 16-bit audio: silence, and a tone at half of full scale.
  private val quiet = Chunk.from(Array.fill[Byte](320)(0))
  private val loud  =
    Chunk.from(Array.tabulate[Byte](320)(i => if i % 2 == 0 then 0 else 0x40))

  private def feed(tx: Pipe[IO, Byte, Unit], chunk: Chunk[Byte], times: Int) =
    Stream.chunk(chunk).repeatN(times.toLong).through(tx).compile.drain

  test("half-duplex audio listens, talks while speech goes on, then listens") {
    virtual {
      FakeModem().flatMap(fake =>
        modem(fake).use { m =>
          ringAndAnswer(fake, m) >>
            m.halfDuplexAudio().use { (rx, tx) =>
              for {
                _     <- feed(tx, quiet, 10)
                idle  <- fake.commands
                _     <- feed(tx, loud, 5)
                _     <- eventually(m.state)(_ == ModemState.VoiceTransmitting)
                _     <- feed(tx, quiet, 40)
                _     <- eventually(m.state)(_ == ModemState.VoiceReceiving)
                _     <- fake.sendBytes(9, 9)
                heard <- rx.take(6).compile.toList
                sent  <- fake.audio
                cmds  <- fake.commands
              } yield (idle, heard, sent, cmds)
            }
        }
      )
    }.map { (idle, heard, sent, commands) =>
      assertEquals(idle.takeRight(1), Vector("AT+VRX"))
      assertEquals(
        commands.takeRight(3),
        Vector("AT+VRX", "AT+VTX", "AT+VRX")
      )
      // The first three speech chunks (the onset) go first, then the rest of
      // the speech and the quiet up to the hold: 29 chunks of silence.
      assertEquals(
        sent.take(1600),
        loud.toVector.take(
          320
        ) ++ loud.toVector ++ loud.toVector ++ loud.toVector ++ loud.toVector
      )
      assertEquals(sent.size, 1600 + 29 * 320)
      // The modem's last audio before the first switch (1 2 3 4), then after.
      assertEquals(heard, List[Byte](1, 2, 3, 4, 9, 9))
    }
  }

  test(
    "ending half-duplex audio while talking hangs up from the transmit turn"
  ) {
    virtual {
      FakeModem().flatMap(fake =>
        modem(fake).use { m =>
          ringAndAnswer(fake, m) >>
            m.halfDuplexAudio().use { (_, tx) =>
              feed(tx, loud, 5) >>
                eventually(m.state)(_ == ModemState.VoiceTransmitting)
            } >>
            (fake.commands, m.state).tupled
        }
      )
    }.map { (commands, state) =>
      assertEquals(commands.takeRight(2), Vector("AT+VTX", "ATH"))
      assertEquals(state, ModemState.Idle)
    }
  }

  test(
    "the far end hanging up while we are still speaking does not fail the modem"
  ) {
    virtual {
      FakeModem().flatMap(fake =>
        modem(fake).use { m =>
          ringAndAnswer(fake, m) >>
            m.halfDuplexAudio().use { (_, tx) =>
              for {
                _ <- fake.sendBytes(0x10, 'h') // DLE h: the far end hung up
                _ <- eventually(m.state)(_ == ModemState.Idle)
                // The next turn is refused: the modem is idle, and that is all.
                _ <- feed(tx, loud, 5)
                _ <- IO.sleep(1.second)
                // A failed modem would end its event stream with the failure.
                _ <- m.events.interruptAfter(1.second).compile.drain
              } yield ()
            }
        }
      )
    }
  }

  test("audio is not written once the far end has hung up") {
    virtual {
      FakeModem().flatMap(fake =>
        modem(fake).use { m =>
          ringAndAnswer(fake, m) >>
            m.halfDuplexAudio().use { (_, tx) =>
              for {
                _      <- feed(tx, loud, 5)
                _      <- eventually(m.state)(_ == ModemState.VoiceTransmitting)
                before <- fake.audio
                _     <- fake.sendBytes(0x10, 'h') // DLE h: the far end hung up
                _     <- eventually(m.state)(_ == ModemState.Idle)
                _     <- feed(tx, loud, 5)
                _     <- IO.sleep(1.second)
                after <- fake.audio
              } yield (before.size, after.size)
            }
        }
      )
    }.map((before, after) => assertEquals(after, before))
  }

  test("half-duplex audio cannot measure IMA ADPCM audio") {
    virtual {
      FakeModem().flatMap(fake =>
        VoiceModem
          .fromTransport(
            fake,
            ModemConfig.default.withSampling(VoiceSamplingMethod.ImaAdpcm8kHz),
            ModemInstrumentation.noop[IO]
          )
          .use(m => ringAndAnswer(fake, m) >> m.halfDuplexAudio().use_.attempt)
      )
    }.map(result =>
      assertEquals(
        result,
        Left(ModemError.UnsupportedAudio(VoiceSamplingMethod.ImaAdpcm8kHz))
      )
    )
  }

  test("a DTMF tone while half-duplex audio is talking does not mix with it") {
    // Speech keeps coming while the tone plays, as when someone says
    // something and presses "open"; without it the quiet would end the turn.
    virtual {
      FakeModem().flatMap(fake =>
        modem(fake).use { m =>
          ringAndAnswer(fake, m) >>
            m.halfDuplexAudio().use { (_, tx) =>
              val keepSpeaking = Stream
                .awakeEvery[IO](20.millis)
                .flatMap(_ => Stream.chunk(loud))
                .through(tx)
                .compile
                .drain
              keepSpeaking.background.surround(
                for {
                  _    <- eventually(m.state)(_ == ModemState.VoiceTransmitting)
                  _    <- m.sendDtmf(DtmfDigit.D6)
                  cmds <- fake.commands
                  st   <- m.state
                } yield (cmds, st)
              )
            }
        }
      )
    }.map { (commands, state) =>
      assertEquals(
        commands.takeRight(5),
        Vector(
          "AT+VTX",
          "AT+VSM=128,8000",
          "AT+VTX",
          "AT+VSM=129,8000",
          "AT+VTX"
        )
      )
      assertEquals(state, ModemState.VoiceTransmitting)
    }
  }
}
