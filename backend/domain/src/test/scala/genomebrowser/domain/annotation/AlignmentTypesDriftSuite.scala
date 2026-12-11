package genomebrowser.domain.annotation

import munit.FunSuite

import java.nio.file.{Files, Path, Paths}
import scala.jdk.CollectionConverters.*

/** The alignment types are listed in two places: AlignmentTypes.scala and `skip_types` in deploy/import.sh. */
class AlignmentTypesDriftSuite extends FunSuite {

  /** The repository root: the nearest ancestor of the working directory that contains deploy/import.sh. */
  private def repoRoot: Path =
    Iterator
      .iterate(Option(Paths.get("").toAbsolutePath))(_.flatMap(p => Option(p.getParent)))
      .takeWhile(_.isDefined)
      .flatten
      .find(p => Files.exists(p.resolve("deploy").resolve("import.sh")))
      .getOrElse(fail("deploy/import.sh not found above the working directory"))

  test("import.sh drops exactly region and the AlignmentTypes") {
    val lines = Files.readAllLines(repoRoot.resolve("deploy").resolve("import.sh")).asScala.toList
    val declared = lines.map(_.trim).filter(_.startsWith("skip_types=")).map(_.stripPrefix("skip_types="))
    assertEquals(declared.size, 1, "exactly one skip_types= line in import.sh")
    val words = declared.head.stripPrefix("\"").stripSuffix("\"").split(" ").toList.filter(_.nonEmpty)
    assertEquals(words.size, words.toSet.size, "no duplicates in skip_types")
    assertEquals(words.toSet, AlignmentTypes.Set + "region")
  }
}
