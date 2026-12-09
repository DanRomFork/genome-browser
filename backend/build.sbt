import Dependencies.*

ThisBuild / scalaVersion := "2.13.18"
ThisBuild / scalacOptions ++= Seq(
  "-Xsource:3",
  "-Xsource-features:case-apply-copy-access",
  "-Wconf:src=src_managed/.*:silent"
)
ThisBuild / semanticdbEnabled := true
ThisBuild / semanticdbVersion := scalafixSemanticdb.revision
ThisBuild / run / fork := true
ThisBuild / Test / fork := true
ThisBuild / javaOptions += "-Duser.timezone=UTC"

// Staged layout (bin/ + lib/) copied into the deploy images; no other packaging formats.
def packagingSettings(script: String): Seq[Setting[_]] = Seq(
  executableScriptName := script,
  makeBatScripts := Seq.empty,
  Universal / javaOptions ++= Seq("-J-XX:MaxRAMPercentage=75", "-Duser.timezone=UTC")
)

lazy val root = (project in file("."))
  .aggregate(domain, testkit, db, api, cli)
  .settings(name := "genome-browser", publish / skip := true)

lazy val domain = (project in file("domain"))
  .settings(
    libraryDependencies ++= commonmark ++ munitTest ++ munitScalacheckTest,
    Test / unmanagedResources += (ThisBuild / baseDirectory).value.getParentFile / "test" / "fixtures" / "tiny" /
      "genomes" / "all" / "GCF" / "000" / "000" / "001" / "GCF_000000001.1_spike" / "GCF_000000001.1_spike_genomic.gff.gz"
  )

lazy val testkit = (project in file("testkit"))
  .dependsOn(domain)
  .settings(
    libraryDependencies ++= doobie ++ flyway ++ testkitLibs,
    // The tiny fixture's annotation, for the db, api and cli tests.
    Compile / unmanagedResources += (ThisBuild / baseDirectory).value.getParentFile / "test" / "fixtures" / "tiny" /
      "genomes" / "all" / "GCF" / "000" / "000" / "001" / "GCF_000000001.1_spike" / "GCF_000000001.1_spike_genomic.gff.gz"
  )

lazy val db = (project in file("db"))
  .dependsOn(domain, testkit % "test->compile")
  .settings(libraryDependencies ++= doobie ++ flyway ++ password4j ++ munitTest ++ doobieMunitTest)

lazy val api = (project in file("api"))
  .enablePlugins(JavaAppPackaging)
  .dependsOn(db, testkit % "test->compile")
  .settings(
    packagingSettings("genome-browser-api"),
    libraryDependencies ++= http4s ++ log4cats ++ logback ++ munitTest ++ log4catsTesting ++ swaggerValidatorTest,
    // openapi.yaml on the test classpath, for the contract validator.
    Test / unmanagedResources += (LocalRootProject / baseDirectory).value.getParentFile / "api" / "openapi.yaml",
    Compile / guardrailTasks := List(
      ScalaServer(
        (LocalRootProject / baseDirectory).value.getParentFile / "api" / "openapi.yaml",
        pkg = "genomebrowser.api.generated",
        framework = "http4s",
        authImplementation = dev.guardrail.AuthImplementation.Simple
      )
    ),
    watchSources += WatchSource((LocalRootProject / baseDirectory).value.getParentFile / "api" / "openapi.yaml")
  )

lazy val cli = (project in file("cli"))
  .enablePlugins(JavaAppPackaging)
  .dependsOn(db, testkit % "test->compile")
  .settings(
    packagingSettings("genome-browser"),
    libraryDependencies ++= decline ++ circe ++ logback ++ munitTest
  )

addCommandAlias("check", "; scalafmtSbtCheck; scalafmtCheckAll; scalafixAll --check; test")
addCommandAlias("fix", "; scalafixAll; scalafmtAll; scalafmtSbt")
