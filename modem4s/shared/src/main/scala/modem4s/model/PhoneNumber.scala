package modem4s.model

import cats.Show

opaque type PhoneNumber = String

object PhoneNumber {
  private val valid = "^[0-9+*#,;Pp!Ww@\\-\\.]+$".r

  def from(number: String): Either[String, PhoneNumber] =
    if valid.matches(number) then Right(number)
    else Left(s"Invalid phone number: $number")

  given Show[PhoneNumber] = Show.show(identity)

  extension (pn: PhoneNumber) def value: String = pn
}
