import sbt._

object Dependencies {

  private val catsEffectVersion = "3.7.1"
  private val fs2Version        = "3.16.0"
  private val log4catsVersion   = "2.8.0"
  private val otel4sVersion     = "1.2.0"

  // Serial ports
  val serial4s = "io.github.max-peroch" %% "serial4s" % "0.3.0"

  // Effects & streaming
  val catsEffect = "org.typelevel" %% "cats-effect" % catsEffectVersion
  val fs2Core    = "co.fs2"        %% "fs2-core"    % fs2Version

  // Logging
  val log4catsCore = "org.typelevel" %% "log4cats-core" % log4catsVersion
  val log4catsNoop =
    "org.typelevel" %% "log4cats-noop" % log4catsVersion % Test

  // Observability
  val otel4sCoreTrace   = "org.typelevel" %% "otel4s-core-trace" % otel4sVersion
  val otel4sCoreMetrics =
    "org.typelevel" %% "otel4s-core-metrics" % otel4sVersion
  val otel4sOteljavaTestkit =
    "org.typelevel" %% "otel4s-oteljava-testkit" % otel4sVersion % Test

  // Testing
  val munit           = "org.scalameta" %% "munit"             % "1.3.6" % Test
  val munitCatsEffect = "org.typelevel" %% "munit-cats-effect" % "2.2.1" % Test
  val catsEffectTestkit =
    "org.typelevel" %% "cats-effect-testkit" % catsEffectVersion % Test
}
