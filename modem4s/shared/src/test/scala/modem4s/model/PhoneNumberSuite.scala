package modem4s.model

import munit.FunSuite

class PhoneNumberSuite extends FunSuite {

  test("apply accepts valid E.164 number") {
    assert(PhoneNumber.from("+15551234567").isRight)
  }

  test("apply accepts digits only") {
    assert(PhoneNumber.from("5551234567").isRight)
  }

  test("apply accepts number with dashes and dots") {
    assert(PhoneNumber.from("555-123.4567").isRight)
  }

  test("apply accepts star and hash") {
    assert(PhoneNumber.from("*67#").isRight)
  }

  test("apply accepts pause characters (comma, P, p, W, w)") {
    assert(PhoneNumber.from("1,800,555,1234").isRight)
    assert(PhoneNumber.from("555P1234").isRight)
    assert(PhoneNumber.from("555W1234").isRight)
  }

  test("apply rejects number with letters") {
    assert(PhoneNumber.from("555ABC1234").isLeft)
  }

  test("apply rejects empty string") {
    assert(PhoneNumber.from("").isLeft)
  }

  test("apply rejects number with spaces") {
    assert(PhoneNumber.from("555 1234").isLeft)
  }

  test("value extension returns underlying string") {
    val num =
      PhoneNumber.from("+15551234567").getOrElse(fail("invalid test fixture"))
    assertEquals(num.value, "+15551234567")
  }
}
