package genomebrowser.api

import munit.FunSuite

import java.nio.file.{Files, Paths}

class ComposeDataMountSuite extends FunSuite {
  private lazy val lines: List[String] = {
    val candidates = List("../deploy/compose.yaml", "../../deploy/compose.yaml", "deploy/compose.yaml")
    val path = candidates.map(Paths.get(_)).find(Files.exists(_)).getOrElse(fail("compose.yaml not found"))
    new String(Files.readAllBytes(path), "UTF-8").linesIterator.toList
  }

  test("deploy/compose.yaml mounts the data directory into the api read-only") {
    val mounts = lines.map(_.trim).filter(l => l.startsWith("- ") && l.contains(":/data"))
    assert(mounts.exists(_.endsWith("/data:/data:ro")), mounts.toString)
  }

  test("every :/data mount that is not the cli's import volume is read-only") {
    val apiStart = lines.indexWhere(_.matches("""^  api:\s*$"""))
    assert(apiStart >= 0, "no api service")
    val apiBlock = lines.drop(apiStart + 1).takeWhile(l => l.isEmpty || l.startsWith("   ") || l.startsWith("  #"))
    val apiMounts = apiBlock.map(_.trim).filter(l => l.startsWith("- ") && l.contains(":/data"))
    assert(apiMounts.nonEmpty, "api has no /data mount")
    apiMounts.foreach(m => assert(m.endsWith(":ro"), m))
  }
}
