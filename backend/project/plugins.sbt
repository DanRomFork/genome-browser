addSbtPlugin("dev.guardrail" % "sbt-guardrail" % "1.0.0-M2")
// the plugin ships without generators; the http4s one must be on the build classpath
libraryDependencies += "dev.guardrail" %% "guardrail-scala-http4s" % "1.0.0-M1"
addSbtPlugin("org.typelevel" % "sbt-tpolecat" % "0.5.7")
addSbtPlugin("org.scalameta" % "sbt-scalafmt" % "2.6.2")
addSbtPlugin("ch.epfl.scala" % "sbt-scalafix" % "0.14.10")
addSbtPlugin("io.spray" % "sbt-revolver" % "0.10.0")
addSbtPlugin("com.github.sbt" % "sbt-native-packager" % "1.13.0")
