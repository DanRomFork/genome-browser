import sbt.*

object Dependencies {
  object V {
    val http4s = "0.23.39"
    val catsEffect = "3.7.1"
    val circe = "0.14.17"
    val doobie = "1.0.0-RC12"
    val flyway = "13.13.0"
    val postgresql = "42.7.15"
    val decline = "2.6.2"
    val munit = "1.3.6"
    val munitScalacheck = "1.3.1"
    val munitCatsEffect = "2.2.1"
    val logback = "1.5.38"
    val log4cats = "2.8.0"
    val testcontainers = "2.0.5"
    val password4j = "1.8.4"
    val commonmark = "0.33.0"
  }

  val doobie = Seq(
    "org.tpolecat" %% "doobie-core" % V.doobie,
    "org.tpolecat" %% "doobie-postgres" % V.doobie,
    "org.tpolecat" %% "doobie-hikari" % V.doobie
  )

  val flyway = Seq(
    "org.flywaydb" % "flyway-core" % V.flyway,
    "org.flywaydb" % "flyway-database-postgresql" % V.flyway,
    "org.postgresql" % "postgresql" % V.postgresql
  )

  val circe = Seq("io.circe" %% "circe-core" % V.circe)

  val http4s = Seq(
    "org.http4s" %% "http4s-ember-server" % V.http4s,
    "org.http4s" %% "http4s-server" % V.http4s,
    "org.http4s" %% "http4s-dsl" % V.http4s,
    "org.http4s" %% "http4s-circe" % V.http4s,
    // generated guardrail code imports the client package
    "org.http4s" %% "http4s-client" % V.http4s
  ) ++ circe

  val commonmark = Seq(
    "org.commonmark" % "commonmark" % V.commonmark,
    "org.commonmark" % "commonmark-ext-gfm-tables" % V.commonmark,
    "org.commonmark" % "commonmark-ext-gfm-strikethrough" % V.commonmark,
    "org.commonmark" % "commonmark-ext-task-list-items" % V.commonmark
  )

  val password4j = Seq("com.password4j" % "password4j" % V.password4j)

  val decline = Seq("com.monovore" %% "decline-effect" % V.decline)

  val log4cats = Seq("org.typelevel" %% "log4cats-slf4j" % V.log4cats)

  val log4catsTesting = Seq("org.typelevel" %% "log4cats-testing" % V.log4cats % Test)

  val logback = Seq("ch.qos.logback" % "logback-classic" % V.logback % Runtime)

  val munitTest = Seq(
    "org.scalameta" %% "munit" % V.munit % Test,
    "org.typelevel" %% "munit-cats-effect" % V.munitCatsEffect % Test
  )

  val swaggerValidatorTest = Seq("com.atlassian.oai" % "swagger-request-validator-core" % "2.46.1" % Test)

  val doobieMunitTest = Seq("org.tpolecat" %% "doobie-munit" % V.doobie % Test)

  val munitScalacheckTest = Seq(
    "org.scalameta" %% "munit-scalacheck" % V.munitScalacheck % Test
  )

  val testkitLibs = Seq(
    "org.testcontainers" % "testcontainers-postgresql" % V.testcontainers,
    "org.scalameta" %% "munit" % V.munit,
    "org.typelevel" %% "munit-cats-effect" % V.munitCatsEffect,
    "ch.qos.logback" % "logback-classic" % V.logback
  )
}
