ThisBuild / scalaVersion := "3.9.0"
ThisBuild / organization := "io.researchfellow"
ThisBuild / version      := "0.1.0-SNAPSHOT"

val caskVersion      = "0.11.3"
val scalatagsVersion = "0.13.1"
val upickleVersion   = "4.4.3"
val jinjavaVersion   = "2.8.5"
val snakeyamlVersion = "2.7"
val sqliteVersion    = "3.54.1.0"
val pdfboxVersion    = "3.0.8"
val slf4jVersion     = "2.0.17"
val munitVersion     = "1.3.6"

lazy val commonSettings = Seq(
  scalacOptions ++= Seq(
    "-deprecation",
    "-feature",
    "-unchecked",
    "-Wunused:all"
  ),
  libraryDependencies ++= Seq(
    "org.scalameta" %% "munit" % munitVersion % Test
  )
)

lazy val root = (project in file("."))
  .aggregate(engine, domain, server)
  .settings(
    name := "research-fellow-scala",
    Compile / run / mainClass := Some("io.researchfellow.server.Main"),
    run := (server / Compile / run).evaluated
  )

lazy val engine = (project in file("modules/engine"))
  .settings(
    name := "research-fellow-engine",
    commonSettings,
    libraryDependencies ++= Seq(
      "com.lihaoyi"        %% "upickle"      % upickleVersion,
      "org.yaml"            % "snakeyaml"    % snakeyamlVersion,
      "com.hubspot.jinjava" % "jinjava"      % jinjavaVersion,
      "org.xerial"          % "sqlite-jdbc"  % sqliteVersion,
      "org.slf4j"           % "slf4j-simple" % slf4jVersion
    )
  )

lazy val domain = (project in file("modules/domain"))
  .dependsOn(engine)
  .settings(
    name := "research-fellow-domain",
    commonSettings,
    libraryDependencies ++= Seq(
      "org.apache.pdfbox" % "pdfbox" % pdfboxVersion
    )
  )

lazy val server = (project in file("modules/server"))
  .dependsOn(engine, domain)
  .settings(
    name := "research-fellow-server",
    commonSettings,
    Compile / run / fork := true,
    Compile / run / connectInput := true,
    Compile / run / baseDirectory := (ThisBuild / baseDirectory).value,
    assembly / mainClass := Some("io.researchfellow.server.Main"),
    assembly / assemblyJarName := "research-fellow.jar",
    assembly / assemblyMergeStrategy := {
      case PathList("META-INF", "services", _*)           => MergeStrategy.concat
      case PathList("META-INF", "versions", _*)           => MergeStrategy.first
      case PathList("META-INF", xs @ _*) if xs.nonEmpty =>
        xs.last.toLowerCase match {
          case "manifest.mf" | "index.list" | "dependencies" => MergeStrategy.discard
          case s if s.endsWith(".sf") || s.endsWith(".dsa") || s.endsWith(".rsa") => MergeStrategy.discard
          case _ => MergeStrategy.first
        }
      case "module-info.class"                            => MergeStrategy.discard
      case "reference.conf" | "application.conf"          => MergeStrategy.concat
      case _                                              => MergeStrategy.first
    },
    libraryDependencies ++= Seq(
      "com.lihaoyi" %% "cask"      % caskVersion,
      "com.lihaoyi" %% "scalatags" % scalatagsVersion
    )
  )
