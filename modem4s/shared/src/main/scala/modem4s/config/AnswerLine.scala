package modem4s.config

/** How a call is answered: the +VLS=<n> selection made when picking up.
  *
  * Values and labels as reported by `AT+VLS=?` on a USR5637 (firmware 1.2.23):
  * T = telephone line, L = local handset, S = speaker, M = microphone. Only
  * selections that include T are representable: selecting T takes the line
  * off-hook, which is how a voice-mode call is answered — and why none of these
  * may be selected while idle, where it makes the line look busy to callers.
  */
enum AnswerLine(val n: Int) {
  case TelephoneLine      extends AnswerLine(1) // "T"
  case HandsetOnLine      extends AnswerLine(3) // "LT"
  case SpeakerOnLine      extends AnswerLine(5) // "ST"
  case SpeakerphoneOnLine extends AnswerLine(7) // "MST"
}
