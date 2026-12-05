package modem4s.internal

import munit.FunSuite
import modem4s.model.{CallerIdInfo, CallerNumber, PhoneNumber}

class AtResponseSuite extends FunSuite {

  test("parse OK (case-insensitive)") {
    assertEquals(AtResponse.parse("OK"), AtResponse.Ok)
    assertEquals(AtResponse.parse("ok"), AtResponse.Ok)
    assertEquals(AtResponse.parse("  OK  "), AtResponse.Ok)
  }

  test("parse ERROR") {
    assertEquals(AtResponse.parse("ERROR"), AtResponse.Error)
  }

  test("parse CONNECT") {
    assertEquals(AtResponse.parse("CONNECT"), AtResponse.Connect)
  }

  test("parse CONNECT VOICE") {
    assertEquals(AtResponse.parse("CONNECT VOICE"), AtResponse.VoiceData)
  }

  test("parse NO CARRIER") {
    assertEquals(AtResponse.parse("NO CARRIER"), AtResponse.NoCarrier)
  }

  test("parse BUSY") {
    assertEquals(AtResponse.parse("BUSY"), AtResponse.Busy)
  }

  test("parse NO ANSWER") {
    assertEquals(AtResponse.parse("NO ANSWER"), AtResponse.NoAnswer)
  }

  test("parse RING") {
    assertEquals(AtResponse.parse("RING"), AtResponse.Ring)
  }

  private val number =
    PhoneNumber.from("5551234567").getOrElse(fail("invalid test fixture"))

  test("parse +VCID with number only") {
    AtResponse.parse("+VCID: 5551234567") match {
      case AtResponse.CallerIdLine(CallerIdInfo(num, name)) =>
        assertEquals(num, CallerNumber.Known(number))
        assertEquals(name, None)
      case other => fail(s"unexpected: $other")
    }
  }

  test("parse +VCID with number and name") {
    AtResponse.parse("+VCID: 5551234567 John Doe") match {
      case AtResponse.CallerIdLine(CallerIdInfo(num, name)) =>
        assertEquals(num, CallerNumber.Known(number))
        assertEquals(name, Some("John Doe"))
      case other => fail(s"unexpected: $other")
    }
  }

  test("parse +VCID for a withheld or unavailable number") {
    assertEquals(
      AtResponse.parse("+VCID: P"),
      AtResponse.CallerIdLine(CallerIdInfo(CallerNumber.Withheld, None))
    )
    assertEquals(
      AtResponse.parse("+VCID: O"),
      AtResponse.CallerIdLine(CallerIdInfo(CallerNumber.Unavailable, None))
    )
  }

  test("parse +VCID keeps a number PhoneNumber can't hold") {
    assertEquals(
      AtResponse.parse("+VCID: 555x"),
      AtResponse.CallerIdLine(
        CallerIdInfo(CallerNumber.Unrecognized("555x"), None)
      )
    )
  }

  test("parse unknown line returns Info") {
    AtResponse.parse("some random modem output") match {
      case AtResponse.Info(line) =>
        assertEquals(line, "some random modem output")
      case other => fail(s"unexpected: $other")
    }
  }
}
