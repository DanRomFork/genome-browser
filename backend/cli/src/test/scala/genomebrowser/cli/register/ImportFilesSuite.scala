package genomebrowser.cli.register

import genomebrowser.cli.register.ImportFixtures.*
import genomebrowser.domain.catalog.*
import genomebrowser.testkit.CatalogFixtures
import munit.FunSuite

class ImportFilesSuite extends FunSuite {
  private val akeys = ImportFiles.AssemblyKeys

  private def problems[A](e: Either[List[String], A]): List[String] = e.left.toOption.getOrElse(Nil)

  // parseKeyValues
  test("parseKeyValues reads a valid assembly.tsv") {
    val m = ImportFiles.parseKeyValues(assemblyTsv(), akeys).toOption.get
    assertEquals(m("accession"), AccNo)
    assertEquals(m("organism"), "Spikeus testensis")
    assertEquals(m("taxon_id"), "900000")
  }

  test("parseKeyValues keeps tabs and spaces inside the value") {
    val m = ImportFiles.parseKeyValues("format\t1\nk\ta b\tc\n", List("k")).toOption.get
    assertEquals(m("k"), "a b\tc")
  }

  test("parseKeyValues ignores blank lines") {
    assert(ImportFiles.parseKeyValues("\nformat\t1\n\nk\tv\n\n", List("k")).isRight)
  }

  test("parseKeyValues rejects a duplicate key") {
    val ps = problems(ImportFiles.parseKeyValues("format\t1\nk\ta\nk\tb\n", List("k")))
    assert(ps.exists(_.contains("duplicate key 'k'")), ps.toString)
  }

  test("parseKeyValues names every missing key, including format") {
    val ps = problems(ImportFiles.parseKeyValues("k\tv\n", List("k", "a", "b")))
    assertEquals(ps, List("missing key 'format'", "missing key 'a'", "missing key 'b'"))
  }

  test("parseKeyValues rejects format 2") {
    val ps = problems(ImportFiles.parseKeyValues("format\t2\nk\tv\n", List("k")))
    assertEquals(ps.size, 1)
    assert(ps.head.contains("'2'"), ps.toString)
  }

  test("parseKeyValues rejects a line without a tab") {
    val ps = problems(ImportFiles.parseKeyValues("format\t1\nnotabhere\n", Nil))
    assert(ps.exists(_.contains("malformed line 'notabhere'")), ps.toString)
  }

  test("parseKeyValues rejects a line with an empty key") {
    assert(ImportFiles.parseKeyValues("format\t1\n\tvalue\n", Nil).isLeft)
  }

  // parseFai
  test("parseFai returns names and lengths in file order") {
    assertEquals(
      ImportFiles.parseFai(fai),
      Right(List("NC_000001.1" -> 5000L, "NC_000002.1" -> 3000L, "NW_000003.1" -> 800L))
    )
  }

  test("parseFai rejects the wrong column count") {
    val ps = problems(ImportFiles.parseFai("a\t10\t0\t80\n"))
    assert(ps.exists(_.contains("expected 5")), ps.toString)
    assert(problems(ImportFiles.parseFai("a\t10\t0\t80\t81\t7\n")).nonEmpty)
  }

  test("parseFai rejects zero, negative and non-numeric lengths") {
    List("0", "-5", "abc", "", "1.5").foreach { len =>
      assert(ImportFiles.parseFai(s"a\t$len\t0\t80\t81\n").isLeft, s"length '$len' accepted")
    }
  }

  test("parseFai accepts a length beyond Int range") {
    assertEquals(ImportFiles.parseFai("big\t3000000000\t0\t80\t81\n"), Right(List("big" -> 3000000000L)))
  }

  test("parseFai reports every bad line") {
    assertEquals(problems(ImportFiles.parseFai("a\t0\t0\t80\t81\nb\tx\t0\t80\t81\n")).size, 2)
  }

  test("parseFai rejects an empty file") {
    assert(ImportFiles.parseFai("").isLeft)
  }

  // parseAliases
  private val names = List("NC_000001.1", "NC_000002.1", "NW_000003.1")

  test("parseAliases returns aliases per sequence in order") {
    assertEquals(
      ImportFiles.parseAliases(aliases, names),
      Right(List(List("1", "CM900001.1", "chr1"), List("2", "CM900002.1", "chr2"), List("scaffold3", "JAAAAA900003.1")))
    )
  }

  test("parseAliases allows a sequence with no aliases") {
    assertEquals(ImportFiles.parseAliases("a\nb\tx\n", List("a", "b")), Right(List(Nil, List("x"))))
  }

  test("parseAliases rejects sequences in a different order") {
    val swapped = aliases.linesIterator.toList.reverse.mkString("\n") + "\n"
    val ps = problems(ImportFiles.parseAliases(swapped, names))
    assert(ps.exists(_.contains("order")), ps.toString)
  }

  test("parseAliases names a missing sequence") {
    val dropped = aliases.linesIterator.toList.take(2).mkString("\n") + "\n"
    val ps = problems(ImportFiles.parseAliases(dropped, names))
    assert(ps.exists(p => p.contains("missing") && p.contains("NW_000003.1")), ps.toString)
  }

  test("parseAliases names an extra sequence") {
    val ps = problems(ImportFiles.parseAliases(aliases + "EXTRA\tx\n", names))
    assert(ps.exists(p => p.contains("unknown") && p.contains("EXTRA")), ps.toString)
  }

  // toRegistration
  private val faiParsed = List("NC_000001.1" -> 5000L, "NC_000002.1" -> 3000L, "NW_000003.1" -> 800L)
  private val aliasesParsed = ImportFiles.parseAliases(aliases, names).toOption.get

  test("toRegistration of the tiny files equals CatalogFixtures.tiny") {
    assertEquals(
      ImportFiles.toRegistration(assemblyMap, manifestMap, faiParsed, aliasesParsed),
      Right(CatalogFixtures.tiny)
    )
  }

  test("toRegistration reports an invalid accession as a CatalogError message") {
    val ps = problems(
      ImportFiles.toRegistration(assemblyMap.updated("accession", "GCA_1.1"), manifestMap, faiParsed, aliasesParsed)
    )
    assert(ps.contains(Accession.from("GCA_1.1").left.toOption.get.message), ps.toString)
  }

  test("toRegistration reports a non-integer and a non-positive taxon id") {
    assert(
      problems(ImportFiles.toRegistration(assemblyMap.updated("taxon_id", "x"), manifestMap, faiParsed, aliasesParsed))
        .exists(_.contains("taxon_id"))
    )
    assertEquals(
      problems(ImportFiles.toRegistration(assemblyMap.updated("taxon_id", "0"), manifestMap, faiParsed, aliasesParsed)),
      List(TaxonId.from(0).left.toOption.get.message)
    )
  }

  test("toRegistration rejects the reserved set id 'sequence'") {
    assert(
      ImportFiles
        .toRegistration(assemblyMap, manifestMap.updated("annotation_set", "sequence"), faiParsed, aliasesParsed)
        .isLeft
    )
  }

  test("toRegistration rejects an alias equal to another sequence's name") {
    val bad = aliasesParsed.updated(0, List("NC_000002.1"))
    val ps = problems(ImportFiles.toRegistration(assemblyMap, manifestMap, faiParsed, bad))
    assert(ps.exists(_.contains("NC_000002.1")), ps.toString)
  }

  test("toRegistration rejects an alias with a space") {
    assert(
      ImportFiles.toRegistration(assemblyMap, manifestMap, faiParsed, aliasesParsed.updated(0, List("a b"))).isLeft
    )
  }

  test("toRegistration collects several problems at once") {
    val ps = problems(
      ImportFiles.toRegistration(
        assemblyMap.updated("accession", "bad").updated("taxon_id", "-1"),
        manifestMap.updated("annotation_set", "sequence"),
        faiParsed,
        aliasesParsed
      )
    )
    assert(ps.size >= 3, ps.toString)
  }

  test("CRLF input parses like LF for tsv, fai and aliases") {
    def crlf(t: String) = t.replace("\n", "\r\n")
    assertEquals(
      ImportFiles.parseKeyValues(crlf(assemblyTsv()), akeys),
      ImportFiles.parseKeyValues(assemblyTsv(), akeys)
    )
    assertEquals(ImportFiles.parseFai(crlf(fai)), ImportFiles.parseFai(fai))
    assertEquals(ImportFiles.parseAliases(crlf(aliases), names), ImportFiles.parseAliases(aliases, names))
  }
}
