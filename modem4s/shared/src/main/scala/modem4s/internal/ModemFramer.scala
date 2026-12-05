package modem4s.internal

import fs2.Chunk

import java.nio.charset.StandardCharsets
import scala.annotation.tailrec

/** Pure, incremental demultiplexer for the modem's byte stream (ITU-T V.253
  * §9.2).
  *
  * The switch between command text and voice data is signalled in-band, so the
  * framer tracks it from the bytes alone: a `CONNECT` / `CONNECT VOICE` line
  * (the response to +VRX / +VTX / +VTR) starts voice data, and DLE ETX ends it.
  * Routing audio therefore never depends on the FSM's view of the state, which
  * lags behind the bytes.
  *
  * The one exception is leaving voice data at the host's request: the USR modem
  * answers the host's DLE ETX with a bare `\r\nOK\r\n` after its last audio,
  * never a DLE ETX. The shell says when it sent DLE ETX ([[leaving]]); only
  * then is that OK looked for in the data, so audio can't be mistaken for it.
  *
  * Assumes CONNECT is only ever sent in response to a voice-data command, which
  * holds in +FCLASS=8 (a voice dial answers OK, not CONNECT).
  */
private[modem4s] object ModemFramer {
  private val DLE: Byte = 0x10

  /** Longest partial line kept. Replies are well under 100 bytes; this only
    * bounds garbage without newlines (wrong baud rate, line noise), keeping its
    * tail so a trailing reply such as `OK` survives.
    */
  private[internal] val MaxLine: Int = 1024

  /** The modem's reply to the host's DLE ETX, when it sends no DLE ETX. */
  private val LeftVoice: Array[Byte] =
    "\r\nOK\r\n".getBytes(StandardCharsets.US_ASCII)

  enum Mode {
    case Command, Voice

    /** Voice data after the host sent DLE ETX: still audio, until DLE ETX or
      * the modem's bare OK.
      */
    case Leaving

    def isVoice: Boolean = this != Command
  }

  /** `line` holds an unterminated command-mode line; `afterDle` is true when
    * the previous chunk ended on a DLE whose code byte hasn't arrived yet;
    * `held` is a tail of the last chunk that could be the start of the modem's
    * OK while [[Mode.Leaving]].
    */
  final case class State(
      mode: Mode,
      line: String,
      afterDle: Boolean,
      held: Chunk[Byte] = Chunk.empty
  )

  object State {
    val initial: State = State(Mode.Command, "", afterDle = false)
  }

  /** The host sent DLE ETX: watch for the modem's OK in the voice data. */
  def leaving(state: State): State =
    if state.mode == Mode.Voice then state.copy(mode = Mode.Leaving) else state

  /** Consume one chunk, returning the new state and the complete frames. */
  def step(state: State, chunk: Chunk[Byte]): (State, List[Frame]) =
    if state.mode == Mode.Leaving then stepLeaving(state, chunk)
    else {
      // Read the chunk's backing array in place: a Chunk is immutable (fs2's
      // contract, whatever the transport), so audio frames can share it
      // without copying.
      val slice = chunk.toArraySlice
      run(state, slice.values, slice.offset, slice.offset + slice.length)
    }

  /** Frame `bytes[from, until)` from `state`. */
  private def run(
      state: State,
      bytes: Array[Byte],
      from: Int,
      until: Int
  ): (State, List[Frame]) = {
    val audioStart = if state.mode.isVoice && !state.afterDle then from else -1
    go(bytes, until, from, state, audioStart, Nil)
  }

  /** Voice data up to the modem's OK, then command mode. Only runs at the end
    * of a session, so copying the chunk is fine.
    */
  private def stepLeaving(
      state: State,
      chunk: Chunk[Byte]
  ): (State, List[Frame]) = {
    val bytes = (state.held ++ chunk).toArray
    val found = bytes.indexOfSlice(LeftVoice)
    // Voice data runs up to the OK, or up to a tail that may start one.
    val cut = if found >= 0 then found else bytes.length - partialMatch(bytes)
    val (before, audio) = run(state.copy(held = Chunk.empty), bytes, 0, cut)
    if before.mode == Mode.Command then {
      // A DLE ETX ahead of the OK already ended voice data: the rest is text.
      val (after, rest) = run(before, bytes, cut, bytes.length)
      (after, audio ++ rest)
    } else if found >= 0 then {
      // Voice data ended as surely as with DLE ETX: say so, so the session's
      // audio stream ends, then the OK.
      val (after, rest) =
        run(State.initial, bytes, found + LeftVoice.length, bytes.length)
      val ended = Frame.Dle(DleEvent.EndOfTransmission) ::
        Frame.Line("OK", AtResponse.Ok) :: rest
      (after, audio ++ ended)
    } else
      (before.copy(held = Chunk.array(bytes, cut, bytes.length - cut)), audio)
  }

  /** Length of the longest tail of `bytes` that starts the modem's OK. */
  private def partialMatch(bytes: Array[Byte]): Int =
    (math.min(LeftVoice.length - 1, bytes.length) to 1 by -1)
      .find(n => bytes.endsWith(LeftVoice.take(n)))
      .getOrElse(0)

  /** @param end
    *   exclusive end of this chunk's bytes within `bytes`
    * @param audioFrom
    *   start index of the pending audio run in voice mode, or -1
    * @param acc
    *   frames emitted so far, in reverse
    */
  @tailrec
  private def go(
      bytes: Array[Byte],
      end: Int,
      i: Int,
      s: State,
      audioFrom: Int,
      acc: List[Frame]
  ): (State, List[Frame]) =
    if i >= end then (s, flushAudio(bytes, audioFrom, i, acc).reverse)
    else {
      val b = bytes(i)
      if s.afterDle then {
        val cleared = s.copy(afterDle = false)
        if b == DLE then
          // DLE DLE: a literal 0x10 audio byte; meaningless in command mode.
          if s.mode.isVoice then
            go(
              bytes,
              end,
              i + 1,
              cleared,
              i + 1,
              Frame.Audio(Chunk(DLE)) :: acc
            )
          else go(bytes, end, i + 1, cleared, -1, acc)
        else
          DleEvent.fromByte(b) match {
            case Some(DleEvent.EndOfTransmission) =>
              val next = cleared.copy(mode = Mode.Command, held = Chunk.empty)
              go(
                bytes,
                end,
                i + 1,
                next,
                -1,
                Frame.Dle(DleEvent.EndOfTransmission) :: acc
              )
            case Some(ev) =>
              val resume = if s.mode.isVoice then i + 1 else -1
              go(bytes, end, i + 1, cleared, resume, Frame.Dle(ev) :: acc)
            case None if s.mode.isVoice =>
              // Unknown DLE code in voice data: keep the byte as audio.
              go(
                bytes,
                end,
                i + 1,
                cleared,
                i + 1,
                Frame.Audio(Chunk(b)) :: acc
              )
            case None =>
              go(bytes, end, i + 1, cleared, -1, acc)
          }
      } else if b == DLE then
        go(
          bytes,
          end,
          i + 1,
          s.copy(afterDle = true),
          -1,
          flushAudio(bytes, audioFrom, i, acc)
        )
      else if s.mode.isVoice then
        // Skip the whole audio run up to the next DLE in one step.
        go(
          bytes,
          end,
          nextDle(bytes, end, i),
          s,
          if audioFrom < 0 then i else audioFrom,
          acc
        )
      else if b == '\n' then {
        val text = s.line.trim
        if text.isEmpty then go(bytes, end, i + 1, s.copy(line = ""), -1, acc)
        else {
          val response = AtResponse.parse(text)
          val voice    = response match {
            case AtResponse.Connect | AtResponse.VoiceData => true
            case _                                         => false
          }
          val next =
            if voice then State(Mode.Voice, "", afterDle = false)
            else s.copy(line = "")
          go(
            bytes,
            end,
            i + 1,
            next,
            if voice then i + 1 else -1,
            Frame.Line(text, response) :: acc
          )
        }
      } else {
        // Append the whole text run up to the next boundary at once.
        val stop = textEnd(bytes, end, i)
        val text = new String(bytes, i, stop - i, StandardCharsets.ISO_8859_1)
        val line = s.line + text
        val kept =
          if line.length > MaxLine then line.takeRight(MaxLine) else line
        go(bytes, end, stop, s.copy(line = kept), -1, acc)
      }
    }

  /** Index of the first '\n' or DLE in `[from, end)`, or `end`. */
  @tailrec
  private def textEnd(bytes: Array[Byte], end: Int, from: Int): Int =
    if from >= end || bytes(from) == '\n' || bytes(from) == DLE then from
    else textEnd(bytes, end, from + 1)

  /** Index of the first DLE in `[from, end)`, or `end`. */
  @tailrec
  private def nextDle(bytes: Array[Byte], end: Int, from: Int): Int =
    if from >= end || bytes(from) == DLE then from
    else nextDle(bytes, end, from + 1)

  private def flushAudio(
      bytes: Array[Byte],
      from: Int,
      until: Int,
      acc: List[Frame]
  ): List[Frame] =
    if from >= 0 && until > from then
      Frame.Audio(Chunk.array(bytes, from, until - from)) :: acc
    else acc
}
