package modem4s.internal

import fs2.Chunk
import modem4s.internal.ModemFramer.{Mode, State}
import modem4s.model.DtmfDigit
import munit.FunSuite

class ModemFramerSuite extends FunSuite {

  private val DLE: Byte = 0x10
  private val ETX: Byte = 0x03

  private def ascii(s: String): Array[Byte] = s.getBytes("US-ASCII")

  /** Feed each array as one chunk; returns the final state and all frames. */
  private def frame(
      chunks: Array[Byte]*
  ): (State, List[Frame]) =
    chunks.foldLeft((State.initial, List.empty[Frame])) {
      case ((s, acc), bytes) =>
        val (next, frames) = ModemFramer.step(s, Chunk.array(bytes))
        (next, acc ++ frames)
    }

  private def lines(frames: List[Frame]): List[String] =
    frames.collect { case Frame.Line(t, _) => t }

  private def audio(frames: List[Frame]): List[Byte] =
    frames.flatMap {
      case Frame.Audio(c) => c.toList
      case _              => Nil
    }

  // ---- command mode ----------------------------------------------------------

  test("splits echo and response lines, trimming \\r") {
    val (_, frames) = frame(ascii("ATZ\r\r\nOK\r\n"))
    assertEquals(lines(frames), List("ATZ", "OK"))
    assertEquals(
      frames.collect { case Frame.Line(_, r) => r },
      List(AtResponse.Info("ATZ"), AtResponse.Ok)
    )
  }

  test("holds a partial line until its newline arrives") {
    val (mid, first) = frame(ascii("O"))
    assertEquals(first, Nil)
    assertEquals(mid.line, "O")
    val (_, frames) = frame(ascii("O"), ascii("K\r\n"))
    assertEquals(lines(frames), List("OK"))
  }

  test("an echo ending in \\r only stays unterminated") {
    val (state, frames) = frame(ascii("ATA\r"))
    assertEquals(frames, Nil)
    assertEquals(state.line, "ATA\r")
  }

  test("skips empty lines") {
    val (_, frames) = frame(ascii("\r\n\r\nOK\r\n"))
    assertEquals(lines(frames), List("OK"))
  }

  test("DLE R in command mode is a ring, not text") {
    val (state, frames) = frame(Array(DLE, 'R'.toByte))
    assertEquals(frames, List(Frame.Dle(DleEvent.RingDetected)))
    assertEquals(state.mode, Mode.Command)
    assertEquals(state.line, "")
  }

  test("DLE split across chunks still decodes the event") {
    val (_, frames) = frame(ascii("OK\r\n") :+ DLE, Array('R'.toByte))
    assertEquals(
      frames,
      List(Frame.Line("OK", AtResponse.Ok), Frame.Dle(DleEvent.RingDetected))
    )
  }

  test("garbage without newlines is capped, and a following reply survives") {
    val garbage  = Array.fill[Byte](5000)('x'.toByte)
    val (mid, _) = frame(garbage)
    assert(mid.line.length <= ModemFramer.MaxLine)
    val (_, frames) = frame(garbage, ascii("\r\nOK\r\n"))
    assert(lines(frames).contains("OK"))
  }

  // ---- entering and leaving voice mode ---------------------------------------

  test("CONNECT switches to voice: following bytes are audio") {
    val (state, frames) =
      frame(ascii("AT+VTR\r\r\nCONNECT\r\n") ++ Array[Byte](1, 2, 3))
    assertEquals(lines(frames), List("AT+VTR", "CONNECT"))
    assertEquals(audio(frames), List[Byte](1, 2, 3))
    assertEquals(state.mode, Mode.Voice)
  }

  test("CONNECT VOICE also switches to voice") {
    val (state, _) = frame(ascii("CONNECT VOICE\r\n"))
    assertEquals(state.mode, Mode.Voice)
  }

  test("audio bytes that look like text are not parsed as lines") {
    val (_, frames) = frame(ascii("CONNECT\r\n"), ascii("OK\r\n"))
    assertEquals(lines(frames), List("CONNECT"))
    assertEquals(audio(frames), ascii("OK\r\n").toList)
  }

  test("DLE ETX ends voice mode; later text is lines again") {
    val (state, frames) = frame(
      ascii("CONNECT\r\n"),
      Array[Byte](7, 8, DLE, ETX) ++ ascii("OK\r\n")
    )
    assertEquals(audio(frames), List[Byte](7, 8))
    assert(frames.contains(Frame.Dle(DleEvent.EndOfTransmission)))
    assertEquals(lines(frames), List("CONNECT", "OK"))
    assertEquals(state.mode, Mode.Command)
  }

  // ---- leaving voice data at the host's request ---------------------------

  private val connected: State =
    frame(ascii("CONNECT\r\n"))._1

  private def leave(chunks: Array[Byte]*): (State, List[Frame]) =
    chunks.foldLeft((ModemFramer.leaving(connected), List.empty[Frame])) {
      case ((s, acc), bytes) =>
        val (next, frames) = ModemFramer.step(s, Chunk.array(bytes))
        (next, acc ++ frames)
    }

  test("once leaving, the modem's bare OK ends voice data") {
    val (state, frames) = leave(Array[Byte](7, 8) ++ ascii("\r\nOK\r\n"))
    assertEquals(audio(frames), List[Byte](7, 8))
    assertEquals(lines(frames), List("OK"))
    // Ended like DLE ETX would, so the session's audio stream ends too.
    assertEquals(
      frames.drop(1).take(1),
      List(Frame.Dle(DleEvent.EndOfTransmission))
    )
    assertEquals(state.mode, Mode.Command)
  }

  test("the modem's OK split across chunks still ends voice data") {
    val (state, frames) =
      leave(Array[Byte](7) ++ ascii("\r\nO"), ascii("K\r\nATH\r\r\nOK\r\n"))
    assertEquals(audio(frames), List[Byte](7))
    assertEquals(lines(frames), List("OK", "ATH", "OK"))
    assertEquals(state.mode, Mode.Command)
  }

  test("a held tail that isn't the OK is released as audio") {
    val (state, frames) = leave(Array[Byte](7, '\r'.toByte), Array[Byte](9))
    assertEquals(audio(frames), List[Byte](7, '\r'.toByte, 9))
    assertEquals(state.mode, Mode.Leaving)
  }

  test("once leaving, DLE ETX still ends voice data") {
    val (state, frames) =
      leave(Array[Byte](7, DLE, ETX) ++ ascii("\r\nOK\r\n"))
    assertEquals(audio(frames), List[Byte](7))
    assertEquals(lines(frames), List("OK"))
    assertEquals(state.mode, Mode.Command)
  }

  test("an OK inside voice data is audio unless the host is leaving") {
    val (state, frames) = frame(ascii("CONNECT\r\n"), ascii("\r\nOK\r\n"))
    assertEquals(lines(frames), List("CONNECT"))
    assertEquals(state.mode, Mode.Voice)
  }

  // ---- DLE inside voice data -------------------------------------------------

  test("DLE DLE in voice data is a literal 0x10 audio byte") {
    val (_, frames) =
      frame(ascii("CONNECT\r\n"), Array[Byte](1, DLE, DLE, 2))
    assertEquals(audio(frames), List[Byte](1, DLE, 2))
  }

  test("DLE events inside voice data split the audio around them") {
    val (_, frames) =
      frame(ascii("CONNECT\r\n"), Array[Byte](1, DLE, '5'.toByte, 2))
    val voice = frames.drop(1)
    assertEquals(
      voice,
      List(
        Frame.Audio(Chunk[Byte](1)),
        Frame.Dle(DleEvent.DtmfTone(DtmfDigit.D5)),
        Frame.Audio(Chunk[Byte](2))
      )
    )
  }

  test("DLE split across chunks in voice data") {
    val (_, frames) =
      frame(ascii("CONNECT\r\n"), Array[Byte](1, DLE), Array('b'.toByte, 2))
    assert(frames.contains(Frame.Dle(DleEvent.BusyTone)))
    assertEquals(audio(frames), List[Byte](1, 2))
  }

  test("chunks that are slices of a larger array respect their offset") {
    // Bytes outside the slice must be ignored in both modes.
    val backing =
      Array[Byte](9, 9) ++ ascii("OK\r\nCONNECT\r\n") ++ Array[Byte](1, 2) ++
        Array[Byte](9, 9)
    val slice           = Chunk.array(backing, 2, backing.length - 4)
    val (state, frames) = ModemFramer.step(State.initial, slice)
    assertEquals(lines(frames), List("OK", "CONNECT"))
    assertEquals(audio(frames), List[Byte](1, 2))
    assertEquals(state.mode, Mode.Voice)
  }

  test("unknown DLE code in voice data is kept as audio") {
    val (_, frames) = frame(ascii("CONNECT\r\n"), Array[Byte](DLE, 0x7f))
    assertEquals(audio(frames), List[Byte](0x7f))
  }
}
