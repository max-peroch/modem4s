package modem4s.internal

import fs2.{Chunk, Pipe}

import scala.annotation.tailrec

/** Encoding side of the DLE-shielded voice stream (ITU-T V.253 §9.2); decoding
  * is done by [[ModemFramer]].
  */
private[modem4s] object DleCodec {
  private val DLE: Byte = 0x10

  /** Escape outgoing audio bytes: 0x10 → DLE DLE. Works on each chunk's
    * primitive array, so bytes are never boxed.
    */
  def encodeAudio[F[_]]: Pipe[F, Byte, Byte] =
    _.chunks.map(escapeChunk).unchunks

  /** The same escaping for a whole chunk at once. */
  def escape(chunk: Chunk[Byte]): Chunk[Byte] = escapeChunk(chunk)

  private def escapeChunk(chunk: Chunk[Byte]): Chunk[Byte] = {
    val slice = chunk.toArraySlice
    val src   = slice.values
    val from  = slice.offset
    val until = from + slice.length
    val dles  = countDle(src, from, until, 0)
    if dles == 0 then chunk
    else {
      val buf = new Array[Byte](slice.length + dles)
      copyEscaped(src, from, until, buf, 0)
      Chunk.array(buf)
    }
  }

  @tailrec
  private def countDle(src: Array[Byte], i: Int, until: Int, n: Int): Int =
    if i >= until then n
    else countDle(src, i + 1, until, if src(i) == DLE then n + 1 else n)

  @tailrec
  private def copyEscaped(
      src: Array[Byte],
      i: Int,
      until: Int,
      buf: Array[Byte],
      j: Int
  ): Unit =
    if i < until then {
      val b = src(i)
      buf(j) = b
      if b == DLE then {
        buf(j + 1) = DLE
        copyEscaped(src, i + 1, until, buf, j + 2)
      } else copyEscaped(src, i + 1, until, buf, j + 1)
    }
}
