package modem4s.internal

/** What [[ModemCore]] reacts to. `R` is the caller's reply handle, opaque to
  * the core (a `Deferred` in production, anything comparable in tests).
  */
private[modem4s] enum CoreInput[+R] {
  case Line(text: String, response: AtResponse)
  case Dle(event: DleEvent)
  case Submit(request: Request, replyTo: R)

  /** Time passing: drives command and ring timeouts. */
  case Tick
}
