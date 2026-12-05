package modem4s.internal

import munit.FunSuite
import cats.effect.SyncIO
import fs2.Stream

class DleCodecSuite extends FunSuite {

  private val DLE: Byte = 0x10

  private def encodeAudio(bytes: Byte*): List[Byte] =
    Stream
      .emits(bytes.toList)
      .through(DleCodec.encodeAudio[SyncIO])
      .compile
      .toList
      .unsafeRunSync()

  // ---- encodeAudio -----------------------------------------------------------

  test("encodeAudio passes through non-DLE bytes unchanged") {
    val result = encodeAudio(0x01, 0x02, 0x03)
    assertEquals(result, List(0x01.toByte, 0x02.toByte, 0x03.toByte))
  }

  test("encodeAudio escapes DLE to DLE DLE") {
    val result = encodeAudio(0x01.toByte, DLE, 0x02.toByte)
    assertEquals(result, List(0x01.toByte, DLE, DLE, 0x02.toByte))
  }

  test("encodeAudio respects a sliced chunk's offset") {
    val backing = Array[Byte](7, 1, DLE, 2, 7)
    val result  = Stream
      .chunk(fs2.Chunk.array(backing, 1, 3))
      .through(DleCodec.encodeAudio[SyncIO])
      .compile
      .toList
      .unsafeRunSync()
    assertEquals(result, List(0x01.toByte, DLE, DLE, 0x02.toByte))
  }

  test("encodeAudio escapes multiple DLE bytes") {
    val result = encodeAudio(DLE, DLE)
    assertEquals(result, List(DLE, DLE, DLE, DLE))
  }
}
