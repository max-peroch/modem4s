# modem4s

A purely functional, FSM-driven interface to V.253 voice modems for the
Typelevel ecosystem, built on [Cats Effect](https://typelevel.org/cats-effect/),
[fs2](https://fs2.io) and [serial4s](https://github.com/max-peroch/serial4s).

Built for the JVM, Scala Native and Scala.js. `VoiceModem(serialSettings, config)` opens the
serial port through serial4s on each of them, and what each needs is serial4s's:

- **JVM:** Java 22 or later, run with `--enable-native-access=ALL-UNNAMED` (serial4s reaches the
  port through the Foreign Function & Memory API).
- **Scala Native:** clang to link; macOS, Linux (glibc 2.42 or newer) and Windows, 64-bit.
- **Scala.js on Node.js:** the program depends on `serialport` (node-serialport 13 or newer).
- **Scala.js in a browser:** Web Serial. The port is named after its USB ids (`usb:2341:0043`);
  the user grants it first through serial4s's `Serial.requestWebSerialPort`, and `PortName`
  matches that name exactly.

`VoiceModem.fromTransport` runs the modem over any other link (see "Other links").

## Installation

```scala
// %%% in a cross project (Scala.js, Scala Native)
libraryDependencies ++= Seq(
  "io.github.max-peroch" %% "modem4s"        % "0.1.0",
  "io.github.max-peroch" %% "modem4s-otel4s" % "0.1.0" // optional: traces and metrics
)
```

## Overview

modem4s controls a USB or serial voice modem over Hayes AT commands with the V.253 voice
extensions:

- **Answering** incoming calls and **dialling** out
- **Voice audio** over DLE-framed serial I/O: receive, transmit, full duplex, and half duplex
  with turn taking for modems whose duplex mode does not work over the serial link
- **DTMF and tones** sent to the line, and DTMF received from it
- **Tone events**: answer tone, busy, fax and data calling tones, silence
- **Caller ID**
- A typed event stream, for any number of subscribers

The modem is a `Resource[F, VoiceModem[F]]`: acquiring it opens the port and initialises the
modem (`ATZ`, `AT+FCLASS=8`, then the settings), and releasing it hangs up if a call is still
up (`ATH`), stops the modem and closes the port. It is developed against a USR 5637 (Conexant chip, firmware 1.2.23); where that modem
departs from the standard, the library does what works on it, and the doc comments say so.

## Quick start

### Answering a call

```scala
import cats.effect.{IO, IOApp}
import modem4s.{ModemEvent, VoiceModem}
import modem4s.config.ModemConfig
import modem4s.model.DtmfDigit
import modem4s.serial.{PortName, SerialSettings}
import org.typelevel.log4cats.LoggerFactory
import org.typelevel.log4cats.noop.NoOpFactory
import serial4s.settings.BaudRate

object Answer extends IOApp.Simple {
  given LoggerFactory[IO] = NoOpFactory[IO]

  // The one port named tty.usbmodem… (macOS); "ttyACM0" on Linux, "COM3" on Windows
  val serial =
    SerialSettings(portName = PortName.usbModem, baudRate = BaudRate.B230400)

  def run: IO[Unit] =
    VoiceModem[IO](serial, ModemConfig.default).use { modem =>
      modem.events
        .collectFirst { case ModemEvent.RingDetected => () }
        .compile
        .drain >>
        modem.answer() >>
        // 5 s of 16-bit audio, then the session ends and hangs up
        modem.receiveAudio().use(_.take(8000L * 2 * 5).compile.drain)
    }
}
```

### Dialling out

```scala
import modem4s.model.PhoneNumber

PhoneNumber.from("+33123456789") match {
  case Left(error)   => IO.raiseError(new IllegalArgumentException(error))
  case Right(number) =>
    VoiceModem[IO](serial, ModemConfig.default).use { modem =>
      modem.dial(number) >>
        modem.events
          .collectFirst { case ModemEvent.CallConnected => () }
          .compile
          .drain >>
        modem.duplexAudio().use { case (received, send) =>
          microphone.through(send).concurrently(received.through(speaker)).compile.drain
        }
    }
}
```

Subscribe to `events` before the call that causes the event, or start the subscription first:
an event is only delivered to subscribers that exist when it happens.

### Events

```scala
modem.events.evalMap {
  case ModemEvent.DtmfReceived(digit)    => IO.println(s"DTMF: $digit")
  case ModemEvent.RemoteHangup           => IO.println("Remote hung up")
  case ModemEvent.CallerIdReceived(info) => IO.println(s"Caller: $info")
  case _                                 => IO.unit
}.compile.drain
```

Each subscriber has an unbounded buffer, so a slow one never stalls the modem. Every ring is its
own `RingDetected`, so a subscriber that missed the first hears the next. The stream fails with
the modem's `ModemError` if the modem stops working, and with `ModemError.Closed` once it is
released.

## Voice audio

Each session is a `Resource`: it enters voice data on acquire, and leaving it ends voice data
(DLE ETX) and hangs up. All need the modem `OffHook` (after `answer`, or a `dial` that
connected).

| Method | Gives | AT command |
|--------|-------|------------|
| `receiveAudio()` | `Stream[F, Byte]` | `AT+VRX` |
| `transmitAudio()` | `Pipe[F, Byte, Unit]` | `AT+VTX` |
| `duplexAudio()` | both | `AT+VTR` |
| `halfDuplexAudio()` | both | `AT+VRX` and `AT+VTX`, switched by speech |

Audio is in the `ModemConfig.sampling` format (`AT+VSM`), 8000 samples a second. Received audio
nobody reads is dropped, oldest first, rather than stalling the modem. Only one receiving
session can be open at a time (`ModemError.AudioSessionBusy`).

**Half duplex.** The USR 5637 cannot do duplex over its serial link: in `AT+VTR` it delivers
about half the samples, badly distorted. `halfDuplexAudio` listens, and turns to talk when the
audio given to the pipe has been speech for `TurnTaking.onset`, then back to listening once it
has been quiet for `TurnTaking.hold`. Feed the pipe continuously, silence included: quiet audio
is how it knows the turn is over. Each switch costs about 0.3 s of received audio. It cannot
measure IMA ADPCM audio (`ModemError.UnsupportedAudio`).

**DTMF.** `sendDtmf` plays the digit as an 8-bit audio tone in a transmit session, not with
`AT+VTS`: on the USR 5637 the single-character `AT+VTS` form makes no tone. During voice data the
session is paused for the tone and resumed. `sendTone` plays one or two frequencies for up to
4 s.

## States

```
          ring             answer                     dial
  Idle ─────────► Ringing ─────────► OffHook ◄───── Dialing(number) ◄──── Idle
    ▲                                 │   ▲  CONNECT
    │ hangup, remote hangup,          │   │ leave the session
    │ ring timeout                    ▼   │
    └───────────────────── VoiceReceiving / VoiceTransmitting / VoiceDuplex
```

| State | Meaning |
|-------|---------|
| `Idle` | No call |
| `Ringing` | Rings are arriving (`RING`); back to `Idle` after `ringTimeout` without one |
| `Dialing(number)` | `ATD` sent, waiting for the call to connect |
| `OffHook` | On a call, ready for voice data |
| `VoiceReceiving` | In `AT+VRX` |
| `VoiceTransmitting` | In `AT+VTX` |
| `VoiceDuplex` | In `AT+VTR` |
| `Failed(error)` | The modem stopped working (e.g. unplugged); reopen it |

An operation from the wrong state fails with `ModemError.IllegalTransition`.

## Configuration

`SerialSettings` says which port, and how to talk to it:

| Field | Default | |
|-------|---------|--|
| `portName` | required | `PortName`: a path (`/dev/ttyACM0`), a port's exact name (`COM3`, `ttyACM0`, `usb:2341:0043`), or a prefix ending in `*` that one port starts with (`tty.usbmodem*`) |
| `baudRate` | 230400 | serial4s's `BaudRate`; the highest standard rate. Only nominal on a USB modem such as the USR 5637 |
| `dataBits`, `stopBits`, `parity` | 8N1 | |
| `flowControl` | off | the serial line's own (RTS/CTS, XON/XOFF), not the modem's `+IFC` |

`ModemConfig` says how to set up the modem. Start from `ModemConfig.default` and change fields
with the `withX` methods:

| Field | Default | AT command | |
|-------|---------|------------|--|
| `gains` | 128 each | `+VGT`, `+VGR`, `+VGM`, `+VGS` | transmit, receive, microphone, speaker |
| `sampling` | `Linear16Bit8kHz` | `+VSM` | also 8-bit linear, A-law, μ-law, IMA ADPCM |
| `answerLine` | `TelephoneLine` | `+VLS` | sent on answer, never at init: it takes the line off-hook |
| `silenceDetect` | not sent | `+VSD` | sensitivity and interval |
| `flowControl` | not sent | `+IFC` | the modem's flow control, `FlowControl(local, remote)` with `Off`, `Software` (XON/XOFF) or `Hardware` (RTS/CTS) each way |
| `callerIdMode` | `Formatted` | `+VCID` | `Off`, `Formatted`, `Raw` |
| `eventMask` | not sent | `+VEM` | not sent keeps every event |
| `inactivityTime` | 10 s | `+VIT` | in tenths of a second |
| `dtmfDuration` | 1.5 s | | how long `sendDtmf` plays a digit |
| `turnTaking` | -45 dBFS, 60 ms, 600 ms | | `halfDuplexAudio`'s speech threshold, onset and hold |
| `commandTimeout` | 5 s | | how long to wait for a command's result |
| `ringTimeout` | 10 s | | no ring for this long ends `Ringing` |

Values with a rule are checked when they are made: `Gain.from`, `Timeout.from`, `Tenths.from`,
`PortName.from`, `PhoneNumber.from` and `DtmfDigit.from` return an `Either`.

## Errors

Operations fail with a `ModemError`:

| Error | Cause |
|-------|-------|
| `IllegalTransition(from, operation)` | The operation is not allowed in this state |
| `ProtocolError(command, code)` | The modem answered with a failure result (`ERROR`, `NO CARRIER`, ...) |
| `CommandTimeout(command)` | No result within `commandTimeout` |
| `InitializationFailed(command, reason)` | A command of the initialisation failed |
| `AudioSessionBusy` | A receiving session is already open |
| `UnsupportedAudio(method)` | Half duplex cannot measure this sampling method |
| `PortFailed(cause)` | The link to the modem failed (unplugged, I/O error); the modem is gone |
| `Closed` | The modem was already released |
| `Unexpected(cause)` | A defect |

A call that does not connect is an event, `CallFailed(reason)`, not an error.

## Other links

`VoiceModem.fromTransport` runs the modem over any `ModemTransport[F]` (a byte stream in and a
pipe out) that the caller opened and still owns, such as a TCP bridge to a modem on another
machine, or an in-memory fake in tests.

## Observability

modem4s-otel4s gives a modem observed with [otel4s](https://typelevel.org/otel4s/):

```scala
import modem4s.otel4s.OtelVoiceModem

OtelVoiceModem[IO](serial, ModemConfig.default, tracer, meter).use { modem => ... }
```

One span per operation (`modem4s.answer`, ...) with its AT commands as child spans, a span per
incoming call (`modem.callSpan`), and metrics. Dialled and caller-ID numbers are never recorded.
Without it, `VoiceModem.apply` takes any `ModemInstrumentation[F]`.

## Architecture

```
VoiceModem[F]            the API
└─ ModemHandle           each operation is a request into the loop
   └─ ModemLoop          one fs2 pipeline: control frames, requests and ticks merged,
      │                  folded through the core, its outputs performed
      ├─ ModemCore       pure: the command in flight, queued requests, timeouts
      │  └─ ModemFsm     pure: call-state transitions
      ├─ AtCommand, AtResponse, ModemFramer, DleCodec    the AT and DLE wire format (V.253)
      └─ ModemTransport  serial4s, or any other byte link
```

The core is pure: every decision is made in `ModemCore` and tested as a function, and the loop
only performs what it decides.
