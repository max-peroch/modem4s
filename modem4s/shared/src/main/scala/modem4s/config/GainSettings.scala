package modem4s.config

final case class GainSettings(
    transmit: Gain = Gain.default,
    receive: Gain = Gain.default,
    microphone: Gain = Gain.default,
    speaker: Gain = Gain.default
)
