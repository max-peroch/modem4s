package modem4s.internal

/** Inputs that drive the FSM */
private[modem4s] enum FsmInput {
  case ResponseReceived(r: AtResponse)
  case DleEventReceived(e: DleEvent)
  case CommandIssued(cmd: AtCommand)

  /** No ring for `ModemConfig.ringTimeout`: the caller gave up. */
  case RingingTimedOut
}
