---
name: build-test
description: How to build, run, and test this Scala/sbt project — sbt commands for compiling, testing, and running.
---

# Build & test

- Compile: `sbt compile`
- Test: `sbt test` (munit); single suite `sbt "testOnly *FooSuite"`, single test `sbt "testOnly *FooSuite -- *test name*"`
- Check (scalafmt, scalafix `--check`, test): `sbt check`
- Fix formatting and lint: `sbt fix` (scalafix runs before scalafmt; keep that order)
- Run: `sbt run` (entry point `trainerbooking.Main`, serves on :8080)
- Dev server: interactive `sbt` then `~reStart`; a non-interactive `sbt reStart` exits and kills the app
- Health check: `curl -s localhost:8080/health` (expects `ok`)
- Package: `sbt package`
- Add library dependencies under `libraryDependencies` in `build.sbt`.
- Warnings are fatal (tpolecat). Tests and run are forked with `-Duser.timezone=UTC`.
- sbt lives at `C:\Program Files (x86)\sbt\bin` and may not be on PATH in agent shells; use the full path.
