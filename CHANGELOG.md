# Changelog

## [Unreleased]

### Added

- First version, moved out of the Buzzer project: `modem4s` (a V.253 voice modem over serial4s,
  as a `Resource[F, VoiceModem[F]]`) and `modem4s-otel4s`
  (traces and metrics through otel4s).
- Built for the JVM, Scala Native and Scala.js, on serial4s 0.3.0: `VoiceModem(serial, config)`
  opens the serial port on each (Node.js through node-serialport, a browser through Web Serial).
