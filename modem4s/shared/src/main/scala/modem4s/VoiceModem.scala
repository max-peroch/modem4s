package modem4s

import cats.effect.{Async, Resource}
import cats.syntax.functor.*
import fs2.{Pipe, Stream}
import modem4s.config.ModemConfig
import modem4s.internal.ModemHandle
import modem4s.model.{DtmfDigit, Frequency, PhoneNumber, ToneDuration}
import modem4s.serial.{SerialPort, SerialSettings}
import org.typelevel.log4cats.LoggerFactory

/** A type-safe, FSM-driven interface to a V.253 voice modem.
  *
  * Obtain an instance via `VoiceModem[F](serial, config)`, or `fromTransport`
  * for any other link. The modem is initialised inside the Resource and torn
  * down on release. Logs go through the given log4cats `LoggerFactory`.
  *
  * Operations fail with a [[ModemError]]: [[ModemError.IllegalTransition]] if
  * the modem isn't in a state that allows them, [[ModemError.CommandTimeout]]
  * or [[ModemError.ProtocolError]] if the modem doesn't accept a command, and
  * [[ModemError.PortFailed]] once the modem is gone (e.g. unplugged), after
  * which it must be reopened.
  */
trait VoiceModem[F[_]] {

  /** Current state; [[ModemState.Failed]] once the modem has stopped working.
    */
  def state: F[ModemState]

  /** Every modem event, to any number of subscribers (each unbounded, so a slow
    * one never stalls the modem). Every ring is its own
    * [[ModemEvent.RingDetected]], so a subscriber that missed the first still
    * hears the next. Fails with the modem's [[ModemError]] if it stops working,
    * and with [[ModemError.Closed]] once the modem is released.
    */
  def events: Stream[F, ModemEvent]

  /** Answer an incoming call by selecting `ModemConfig.answerLine` (voice-mode
    * `ATA` is not used: the USR modem never acknowledges it). Must be in
    * [[ModemState.Ringing]].
    */
  def answer(): F[Unit]

  /** Hang up the current call, from any state; during voice data the modem
    * leaves voice mode (DLE ETX) first.
    */
  def hangup(): F[Unit]

  /** Dial an outgoing call.  Must be in [[ModemState.Idle]]. */
  def dial(number: PhoneNumber): F[Unit]

  /** Enter voice-receive mode. Resource finalizer sends DLE+ETX then ATH. Must
    * be in [[ModemState.OffHook]]; only one receiving session (this or
    * [[duplexAudio]]) can be open at a time, or it fails with
    * [[ModemError.AudioSessionBusy]]. Audio nobody reads is dropped, oldest
    * first, rather than stalling the modem.
    */
  def receiveAudio(): Resource[F, Stream[F, Byte]]

  /** Enter voice-transmit mode. Resource finalizer sends DLE+ETX then ATH. Must
    * be in [[ModemState.OffHook]]. The pipe may be used by several streams at
    * once: one writer owns the port.
    */
  def transmitAudio(): Resource[F, Pipe[F, Byte, Unit]]

  /** Enter full-duplex voice mode. Resource finalizer sends DLE+ETX then ATH.
    * Must be in [[ModemState.OffHook]]; see [[receiveAudio]] and
    * [[transmitAudio]] for how each direction behaves.
    */
  def duplexAudio(): Resource[F, (Stream[F, Byte], Pipe[F, Byte, Unit])]

  /** Half-duplex voice for a modem that cannot do duplex over its serial link
    * (the USR5637 delivers about half the samples, badly distorted): the modem
    * listens to the far end, and turns to talk when the audio given to the pipe
    * is speech (see [[config.TurnTaking]]), then back to listening once that
    * has stopped. The pipe is meant to be fed continuously, silence included:
    * quiet audio is how it knows the turn is over.
    *
    * The received stream carries on across turns, with nothing in it for the
    * moments the modem is talking or switching (about 0.3 s each way). Audio to
    * send is only passed on while talking; the speech that starts a turn is
    * kept and sent first. Must be in [[ModemState.OffHook]]; fails with
    * [[ModemError.UnsupportedAudio]] for IMA ADPCM sampling, which cannot be
    * measured. Ending it hangs up, like the other sessions.
    */
  def halfDuplexAudio(): Resource[F, (Stream[F, Byte], Pipe[F, Byte, Unit])]

  /** Send a DTMF digit to the line as an 8-bit audio tone (on the USR5637, no
    * `+VTS` digit ever reached a door intercom): the modem is put in a transmit
    * session for the tone and its sampling method restored. During voice data
    * the session is paused for it and then resumed: received audio carries on
    * in the same stream, and audio sent in the meantime is dropped. The tone
    * lasts [[config.ModemConfig.dtmfDuration]] plus 0.6 s of silence around it.
    */
  def sendDtmf(digit: DtmfDigit): F[Unit]

  /** Play one or two frequencies for `duration` (at most 4 s). */
  def sendTone(
      freq1: Frequency,
      freq2: Option[Frequency],
      duration: ToneDuration
  ): F[Unit]
}

/** `VoiceModem(serialSettings, config)` opens a serial port through serial4s
  * (on the JVM, Scala Native, Node.js and Web Serial: see serial4s for what
  * each needs). [[VoiceModem.fromTransport]] runs over any other link.
  */
object VoiceModem {

  /** Open the serial port `serial` describes, initialise the modem, start the
    * background reader. All resources are released when the outer Resource is
    * finalised, after hanging up if a call is still up. `instrumentation`
    * observes it (see modem4s-otel4s); off by default.
    */
  def apply[F[_]: Async: LoggerFactory](
      serial: SerialSettings,
      config: ModemConfig,
      instrumentation: ModemInstrumentation[F]
  ): Resource[F, VoiceModem[F]] =
    SerialPort
      .open[F](serial)
      .flatMap(fromTransport(_, config, instrumentation))

  def apply[F[_]: Async: LoggerFactory](
      serial: SerialSettings,
      config: ModemConfig
  ): Resource[F, VoiceModem[F]] =
    apply(serial, config, ModemInstrumentation.noop[F])

  /** Run the modem over a link the caller opened and still owns. */
  def fromTransport[F[_]: Async: LoggerFactory](
      transport: ModemTransport[F],
      config: ModemConfig,
      instrumentation: ModemInstrumentation[F]
  ): Resource[F, VoiceModem[F]] =
    ModemHandle
      .resource[F](transport, config, instrumentation)
      .widen[VoiceModem[F]]
}
