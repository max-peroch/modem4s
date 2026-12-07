# Changelog

## [Unreleased]

## [0.2.0] - 2026-12-07

### Changed

- `SerialSettings.baudRate` defaults to 230400 (the highest standard rate), not 9600. On a USB
  modem the rate is only nominal; on a real serial line, set the rate the modem expects.

## [0.1.0] - 2026-12-05

### Added

- First version, moved out of the Buzzer project: `modem4s` (a V.253 voice modem over serial4s,
  as a `Resource[F, VoiceModem[F]]`) and `modem4s-otel4s`
  (traces and metrics through otel4s).
- Built for the JVM, Scala Native and Scala.js, on serial4s 0.3.0: `VoiceModem(serial, config)`
  opens the serial port on each (Node.js through node-serialport, a browser through Web Serial).
- `PortName` matches a port's exact name, or a prefix written with a trailing `*` that exactly one
  port starts with (`tty.usbmodem*`): `COM1` never opens `COM10`. `SerialSettings.portName` has no
  default (each system names its ports differently); `SerialPortError.AmbiguousPort` reports a
  prefix several ports start with.
- `config.FlowControl` takes `FlowControl.Mode` (`Off`, `Software`, `Hardware`) each way, not
  `+IFC`'s numbers.

[Unreleased]: https://github.com/max-peroch/modem4s/compare/v0.2.0...HEAD
[0.2.0]: https://github.com/max-peroch/modem4s/compare/v0.1.0...v0.2.0
[0.1.0]: https://github.com/max-peroch/modem4s/releases/tag/v0.1.0
