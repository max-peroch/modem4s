package modem4s.config

final case class SilenceDetection(
    sensitivity: SilenceSensitivity = SilenceSensitivity.disabled,
    // Sent as +VSD's silence interval, which V.253 specifies in tenths.
    hangoverTime: Tenths = Tenths.trusted(0)
)
