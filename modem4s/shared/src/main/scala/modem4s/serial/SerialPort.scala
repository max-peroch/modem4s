package modem4s.serial

import cats.effect.*
import cats.syntax.all.*
import fs2.{Pipe, Stream}
import modem4s.ModemTransport
import org.typelevel.log4cats.LoggerFactory
import serial4s.Serial
import serial4s.errors.{PlatformError, SerialException}

/** A serial4s port as the modem's byte link.
  *
  * `read` fails with `SerialException.Read` if the device goes away, so a
  * consumer never mistakes an unplugged modem for a quiet one.
  */
private[modem4s] object SerialPort {

  def open[F[_]: Async: LoggerFactory](
      settings: SerialSettings
  ): Resource[F, ModemTransport[F]] = {
    val logger = LoggerFactory[F].getLoggerFromClass(SerialPort.getClass)
    for {
      serial <- Resource.eval(binding[F])
      path   <- Resource.eval(find(serial, settings.portName))
      port   <- serial.open(path, settings.line).evalMap {
        case Right(port) => port.pure[F]
        case Left(error) =>
          Async[F].raiseError(SerialException.Open(error))
      }
      _ <- Resource.make(logger.info(s"Serial port opened: $path"))(_ =>
        logger.info(s"Serial port closed: $path")
      )
    } yield new ModemTransport[F] {
      val read: Stream[F, Byte]      = port.reads
      val write: Pipe[F, Byte, Unit] = port.writes
    }
  }

  private def binding[F[_]: Async]: F[Serial[F]] =
    Serial.make[F].flatMap {
      case Right(serial) => serial.pure[F]
      case Left(error)   => Async[F].raiseError(unsupported(error))
    }

  /** The platform's reason, as text. */
  private[serial] def unsupported(error: PlatformError): SerialPortError =
    error match {
      case PlatformError.Unsupported(reason) =>
        SerialPortError.Unsupported(reason)
    }

  private def find[F[_]: Async](
      serial: Serial[F],
      name: PortName
  ): F[String] =
    serial.list.flatMap {
      case Left(error) =>
        Async[F].raiseError(
          SerialException.Listing(error)
        )
      case Right(ports) => name.find(ports).liftTo[F]
    }
}
