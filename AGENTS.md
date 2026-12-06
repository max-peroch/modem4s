# AGENTS.md

modem4s drives a V.253 voice modem (Hayes AT commands with the voice extensions) from Scala 3,
on cats-effect and fs2: answering and dialling, voice audio over DLE-framed serial I/O (receive,
transmit, duplex and half-duplex turn taking), DTMF and tones, caller ID, and a typed event
stream. It talks to the port through [serial4s](https://github.com/max-peroch/serial4s). It is
open source (Apache 2.0). The modem it is developed against is a USR 5637 (USB, Conexant
chip, firmware 1.2.23).

Read [README.md](README.md) for what the library does, and
[docs/resources.md](docs/resources.md) for the modem manuals and the working code found on this
hardware. The style rules are in [`.claude/rules/`](.claude/rules): follow them. They are
written with concrete `IO`, but the library API is generic in `F[_]` (tagless final): read `IO`
in a rule as `F`. Ask for the weakest typeclass that does the job; NEVER mention `IO` in `main`.
Tests use `IO` through `CatsEffectSuite`. `/scala-audit` reviews code against the rules.

## Modules

```
modem4s          the library: VoiceModem[F], config, model, the pure core and its fs2 shell
modem4s-otel4s   ModemInstrumentation backed by otel4s: traces and metrics
```

Both are sbt `crossProject`s (`CrossType.Full`) for the JVM, Scala Native and Scala.js
(`modem4sJVM`, `modem4sNative`, `modem4sJS`, and the same for `modem4sOtel4s`). Everything is in
`shared/`, the serial port too: serial4s (0.3.0 or newer) is cross-built, and `modem4s.serial` uses
only its public API. `jvm/` holds only the tools run from Test (`OpenModem`, `PtySmoke`). The
otel4s tests read spans through the OpenTelemetry
Java SDK testkit, so they run on the JVM only. Scala.js has no `java.util.Locale`: do not use it in
`shared/`.

Reading the settings from a config file is the application's job: there is no pureconfig module.

## Packages

```
modem4s           VoiceModem[F] (the public API), ModemState, ModemEvent, ModemError, CallFailure,
                    FailureCode, Operation, ModemTransport[F], ModemInstrumentation[F], CallerTrace
modem4s.config    ModemConfig and what it is made of: Gain, GainSettings, Dbfs, SilenceDetection,
                    EventMask, TurnTaking, Timeout, Tenths, AnswerLine, ...   valid values only
modem4s.model     PhoneNumber, DtmfDigit, Frequency, ToneDuration, CallerIdInfo, CallerNumber
modem4s.serial    SerialPort, SerialSettings, PortName   the serial4s edge: opens the port as a
                    ModemTransport
modem4s.internal  everything else, private[modem4s]:
  pure            ModemFsm (call-state transitions), ModemCore (the modem as a ReaderWriterState
                    program over CoreModel, CoreInput and CoreOutput), TurnMachine, SpeechLevel,
                    AtCommand, AtResponse, DleCodec, DleEvent, ModemFramer, DtmfAudio
  effectful       ModemLoop (one fs2 pipeline: control frames, requests and ticks merged, folded
                    through ModemCore with mapAccumulate, outputs performed), ModemHandle (the
                    VoiceModem over the loop), GuardedInstrumentation
modem4s.otel4s    OtelModemInstrumentation, OtelVoiceModem, TracedVoiceModem, ObservedVoiceModem
```

**The core is pure.** `ModemFsm`, `ModemCore`, `TurnMachine` and the codecs import no
`cats.effect` and no fs2 stream or I/O (`fs2.Chunk` and `Pipe` for byte codecs are fine). Every
decision (which command is in flight, which response ends it, timeouts, turn changes) is made in
the core and tested there as a pure function. The loop only merges inputs, stamps the time and
performs the outputs. A new behaviour goes in the core, with a `ModemCoreSuite` test, not in
`ModemHandle`.

Test helpers: `FakeModem` (a modem behind an in-memory `ModemTransport`, also used by
modem4s-otel4s's tests). `modem4s.tools` (in `Test`) holds programs, not tests: `OpenModem` opens
the real modem; `PtySmoke` runs the real serial path against `scripts/fake-pty-modem.py`.

## Rules

1. **Modem behaviour.** ALWAYS check AT commands, result codes and DLE codes against V.253 and
   the modem's own manual ([docs/resources.md](docs/resources.md)). NEVER write them from memory,
   and cite the source in the doc comment. Manuals and modems disagree: what the USR 5637 actually
   does wins, and a behaviour measured on it is documented as measured (with the firmware), next
   to the code that relies on it. If you cannot read the part that matters, say so.
2. **The pure core stays pure.** See "Packages". Protocol state machines are pure functions of
   (state, input) to (state, outputs). Time comes in as an input (`CoreInput.Tick`, `Env.now`),
   never read inside the core.
3. **Types.** NEVER use `throw`, `null`, `return`, `???` or a Boolean mode flag. NEVER add a `var`
   outside a marked hot loop. Failures are values (`Either`, an enum of errors) and the public
   failures are `ModemError` cases. Make invalid values unrepresentable: opaque types, enums and
   smart constructors (`Gain`, `DtmfDigit`, `PhoneNumber`, `ToneDuration`).
4. **Resources.** The modem is a `Resource[F, VoiceModem[F]]`: initialised on acquire; hung up if
   a call is still up, stopped and released on cancel and on error, in reverse order of
   acquisition. A voice session is a `Resource` too: leaving it ends voice data (DLE ETX) before
   anything else is sent, then hangs up. NEVER leave the line off-hook: a modem left at
   `AT+VLS=1` holds the line, and the far end hears busy.
5. **Instrumentation never fails the modem.** Hooks run on the loop: they are cheap, and a hook
   that fails is logged and ignored (`GuardedInstrumentation`). modem4s depends on no telemetry
   library; otel4s lives in modem4s-otel4s.
6. **Tests.** Every change ships with tests. ALWAYS plant the bug the test is for, see it fail,
   and restore the file: a green first run proves little. A mutation that leaves a value unused
   fails to compile (`-Werror`) and proves nothing, so keep the value in use. Test the core as
   pure functions, the shell against `FakeModem`, and time with `TestControl`. NEVER sleep for a
   fixed time to wait for a byte or a state. Test cancellation and release, not only the happy
   path.
7. **Hardware.** Tests never need a real modem or phone line. NEVER open a real port
   (`/dev/cu.*`, `/dev/tty.usbmodem*`, `/dev/ttyACM*`) in a test or a script unless the maintainer
   says so, and tell them first. On the real modem, NEVER dial (`ATD`), answer (`ATA`, `AT+VLS=1`),
   store a profile (`AT&W`) or flash firmware without being asked: those reach a phone line or
   change the device. Run `OpenModem` and `PtySmoke` only when asked.
8. **Build.** Run `sbt` from the repository root only, and put settings in `build.sbt` (versions in
   `project/Dependencies.scala`). The JDK is 22 or newer: serial4s uses FFM, and forked tests set
   `--enable-native-access=ALL-UNNAMED`. `sbt testFull` runs the three platforms: Scala Native
   needs clang, Scala.js needs Node.js. On Linux, `docker/test-linux.sh` runs the whole check in
   Docker on Ubuntu 25.10, as CI does: serial4s's Linux backend needs glibc 2.42, newer than most
   hosts have. `-Wunused:all -Werror` makes an unused import a build error. scalafmt runs on
   compile and re-wraps lines: read a file again before you edit it twice.
   The full check:

   ```
   sbt "scalafmtSbtCheck; scalafmtCheckAll; testFull; doc"
   ```

   One suite: `sbt "modem4s/testOnly modem4s.internal.ModemCoreSuite"`. One test:
   `... -- --tests=.*regex.*`. A test run that times out can leave the sbt server spinning: check
   `ps` and restart sbt before you measure anything.
9. **Performance.** Voice data is 8000 samples a second each way, through one loop. ALWAYS
   measure: run `uptime` first, and compare allocation and CPU time, not latency, on a busy
   machine. Do not allocate per byte on the audio path. Say what you did not measure.
10. **Documentation.** Change `README.md` and `CHANGELOG.md` (`[Unreleased]`) with a user-visible
    change. Document the non-obvious: why, limits, what the modem does that the manual does not
    say, and what is not done. Add modem documents to `docs/resources.md`. NEVER keep a running
    log of work in the repository: git has it.
11. **Language.** Write short, plain sentences. State results with the numbers, and say what was
    not verified or not done. Name people with they/them unless their pronouns are known.
12. **Commits.** Commit only when asked. List the paths (`git commit -- path ...`): NEVER
    `git add -A` or `git commit -a`. A commit says what changed and why. NEVER touch files in
    `.claude/` that are staged but not part of your change.
13. **Pinned versions.** Scala stays on 3.9.0 (LTS), as in serial4s, sound4s and softphone4s.
    Change a pinned version only when asked, and say why.
14. **Releasing.** Push a tag `vX.Y.Z` on `main`: the `publish` job in `ci.yml` runs
    `sbt ci-release` (the version comes from the tag) once the build passes. It needs the secrets
    `PGP_SECRET`, `PGP_PASSPHRASE`, `SONATYPE_USERNAME` and `SONATYPE_PASSWORD`. Move the
    `[Unreleased]` notes in `CHANGELOG.md` under the version first. NEVER tag without being asked.
