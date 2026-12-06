ThisBuild / scalaVersion := "3.9.0"
ThisBuild / organization := "io.github.max-peroch"
ThisBuild / homepage     := Some(uri("https://github.com/max-peroch/modem4s"))
ThisBuild / licenses     := List(License.Apache2)
ThisBuild / developers   := List(
  Developer(
    "max-peroch",
    "Maxime Perocheau",
    "max.peroch@hotmail.fr",
    uri("https://perocheau.com")
  )
)
ThisBuild / scalafmtOnCompile := true
ThisBuild / scalacOptions     := Seq(
  "-Wunused:all",
  "-Werror"
)

// Linking a Scala Native binary needs a lot of memory; do one at a time.
Global / concurrentRestrictions += Tags.limit(NativeTags.Link, 1)

import Dependencies._

// The published modules are checked, in binary compatibility, against the
// version released before the one being built (`mimaReportBinaryIssues`).
lazy val againstLastRelease = Seq(
  mimaPreviousArtifacts := previousStableVersion.value
    .map(version => organization.value %% moduleName.value % version)
    .toSet
)

// On the JVM the modem is on a serial port, through serial4s: FFM
// (java.lang.foreign), final in JDK 22, and native access for the tests and
// the tools run from Test (OpenModem, PtySmoke).
lazy val jvmSerial = Seq(
  scalacOptions ++= Seq("-release", "22"),
  Test / fork := true,
  Test / javaOptions ++= Seq("--enable-native-access=ALL-UNNAMED")
)

// The library is built for the JVM, Scala.js and Scala Native, all of it in
// modem4s/shared, the serial port too (serial4s is cross-built). modem4s/jvm
// holds only the tools run from Test (OpenModem, PtySmoke).
// cats-effect-testkit's scalacheck is built against Scala Native's
// test-interface 0.5.8; the plugin's newer one replaces it (same 0.5 line). The
// Windows CI runner's Visual Studio headers refuse a clang older than their
// own release, and Microsoft's documented switch lets it compile.
lazy val nativeTests = Seq(
  libraryDependencySchemes += "org.scala-native" % "test-interface_native0.5_3" % VersionScheme.Always,
  nativeConfig ~= { config =>
    if (scala.util.Properties.isWin)
      config.withCompileOptions(
        _ :+ "-D_ALLOW_COMPILER_AND_STL_VERSION_MISMATCH"
      )
    else config
  }
)

lazy val modem4s = crossProject(JVMPlatform, JSPlatform, NativePlatform)
  .crossType(CrossType.Full)
  .in(file("modem4s"))
  .settings(
    againstLastRelease,
    name := "modem4s",
    libraryDependencies ++= Seq(
      catsEffect,
      fs2Core,
      serial4s,
      log4catsCore,
      munit,
      munitCatsEffect,
      catsEffectTestkit,
      log4catsNoop
    )
  )
  .jvmSettings(jvmSerial)
  .nativeSettings(nativeTests)

lazy val modem4sOtel4s = crossProject(JVMPlatform, JSPlatform, NativePlatform)
  .crossType(CrossType.Full)
  .in(file("modem4s-otel4s"))
  // Tests reuse modem4s's FakeModem.
  .dependsOn(modem4s % "compile->compile;test->test")
  .settings(
    againstLastRelease,
    name := "modem4s-otel4s",
    libraryDependencies ++= Seq(otel4sCoreTrace, otel4sCoreMetrics)
  )
  // The tests read the spans and metrics through the OpenTelemetry Java SDK's
  // testkit, so they run on the JVM only.
  .jvmSettings(
    jvmSerial,
    libraryDependencies ++= Seq(munit, munitCatsEffect, otel4sOteljavaTestkit)
  )
  .nativeSettings(nativeTests)

lazy val root = rootProject
  .aggregate(
    modem4s.jvm,
    modem4s.js,
    modem4s.native,
    modem4sOtel4s.jvm,
    modem4sOtel4s.js,
    modem4sOtel4s.native
  )
  .settings(
    name           := "modem4s-root",
    publish / skip := true
  )
