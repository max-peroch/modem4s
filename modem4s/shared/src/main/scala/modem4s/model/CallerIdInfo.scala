package modem4s.model

import cats.Show
import cats.syntax.show.*

final case class CallerIdInfo(number: CallerNumber, name: Option[String])

object CallerIdInfo {
  given Show[CallerIdInfo] = Show.show(info =>
    info.name.fold(info.number.show)(name => show"$name <${info.number}>")
  )
}
