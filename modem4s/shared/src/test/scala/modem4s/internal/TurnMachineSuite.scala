package modem4s.internal

import modem4s.config.TurnTaking
import modem4s.internal.TurnMachine.{Frame, Phase, Turn}
import munit.FunSuite

import scala.concurrent.duration.*

class TurnMachineSuite extends FunSuite {

  private val settings = TurnTaking() // onset 60 ms, hold 600 ms
  private val twenty   = 20.millis

  private def loud(length: FiniteDuration = twenty)  = Frame(true, length)
  private def quiet(length: FiniteDuration = twenty) = Frame(false, length)

  /** Feed `frames`, returning the final phase and every turn in order. */
  private def run(
      frames: Frame*
  ): (Phase, List[Turn]) =
    frames.foldLeft((TurnMachine.start, List.empty[Turn])) {
      case ((phase, turns), frame) =>
        val (next, turn) = TurnMachine.step(settings, phase, frame)
        (next, turns ++ turn)
    }

  test("quiet audio keeps listening") {
    assertEquals(run(List.fill(50)(quiet())*), (TurnMachine.start, Nil))
  }

  test("speech shorter than the onset does not take a turn") {
    val (phase, turns) = run(loud(), loud(), quiet(), loud(), loud(), quiet())
    assertEquals(turns, Nil)
    assertEquals(phase, TurnMachine.start)
  }

  test("speech for the onset takes the turn to talk") {
    val (phase, turns) = run(loud(), loud(), loud())
    assertEquals(turns, List(Turn.Talk))
    assertEquals(phase, Phase.Talking(Duration.Zero))
  }

  test("one long frame of speech is enough") {
    assertEquals(run(loud(100.millis))._2, List(Turn.Talk))
  }

  test("a pause shorter than the hold keeps talking") {
    val (phase, turns) =
      run(List.fill(3)(loud()) ++ List.fill(10)(quiet()) ++ List(loud())*)
    assertEquals(turns, List(Turn.Talk))
    assertEquals(phase, Phase.Talking(Duration.Zero))
  }

  test("quiet for the hold goes back to listening") {
    val (phase, turns) =
      run(List.fill(3)(loud()) ++ List.fill(30)(quiet())*)
    assertEquals(turns, List(Turn.Talk, Turn.Listen))
    assertEquals(phase, TurnMachine.start)
  }

  test("the hold is counted from the last speech") {
    val (_, turns) = run(
      List.fill(3)(loud()) ++ List.fill(29)(quiet()) ++ List(loud()) ++
        List.fill(29)(quiet())*
    )
    assertEquals(turns, List(Turn.Talk))
  }

  test("a stretch with no audio at all counts as quiet") {
    val (_, turns) = run(
      List.fill(3)(loud()) ++ List.fill(6)(quiet(100.millis))*
    )
    assertEquals(turns, List(Turn.Talk, Turn.Listen))
  }

  test("it can take turns again after listening") {
    val one = List.fill(3)(loud()) ++ List.fill(30)(quiet())
    assertEquals(
      run((one ++ one)*)._2,
      List(Turn.Talk, Turn.Listen, Turn.Talk, Turn.Listen)
    )
  }
}
