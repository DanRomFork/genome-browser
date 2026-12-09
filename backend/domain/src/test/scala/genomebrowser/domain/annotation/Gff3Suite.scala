package genomebrowser.domain.annotation

import genomebrowser.domain.annotation.AnnotationTestSupport.*
import munit.FunSuite

class Gff3Suite extends FunSuite {

  private def row(line: String): Gff3.Row =
    Gff3.parseLine(line).fold(m => fail(s"expected a parse: $m"), _.getOrElse(fail("expected a row")))

  private def attrs(c9: String): Map[String, String] =
    Gff3.attributes(c9).fold(m => fail(s"expected attributes: $m"), identity)

  private def attrError(c9: String): String =
    Gff3.attributes(c9).swap.getOrElse(fail(s"expected an error for $c9"))

  private def lineError(line: String): String =
    Gff3.parseLine(line).swap.getOrElse(fail(s"expected an error for $line"))

  // ---- attributes ----

  test("percent-decoding of comma, semicolon, equals, percent and tab") {
    assertEquals(
      attrs("Note=a%2Cb%3Bc%3Dd%25e%09f"),
      Map("Note" -> "a,b;c=d%e\tf")
    )
  }

  test("escapes are case-insensitive hex and keys are decoded too") {
    assertEquals(attrs("N%61me=%2c%2C"), Map("Name" -> ",,"))
  }

  test("plus stays plus") {
    assertEquals(attrs("Name=a+b"), Map("Name" -> "a+b"))
  }

  test("multi-byte UTF-8 escapes decode to one character") {
    assertEquals(attrs("Name=%E2%82%AC5"), Map("Name" -> "€5"))
  }

  test("literal non-ASCII text passes through") {
    assertEquals(attrs("Name=naïve"), Map("Name" -> "naïve"))
  }

  test("escaped value mixed with plain runs") {
    assertEquals(attrs("Name=ab%3Bcd%3Bef"), Map("Name" -> "ab;cd;ef"))
  }

  test("multi-value attributes stay comma-joined") {
    assertEquals(
      attrs("Dbxref=GeneID:1,GenBank:X;Parent=a,b"),
      Map("Dbxref" -> "GeneID:1,GenBank:X", "Parent" -> "a,b")
    )
  }

  test("escaped comma is not a separator and stays in the value") {
    assertEquals(attrs("Parent=a%2Cb"), Map("Parent" -> "a,b"))
  }

  test("empty value is allowed") {
    assertEquals(attrs("Note="), Map("Note" -> ""))
  }

  test("dot and empty column 9 give no attributes") {
    assertEquals(attrs("."), Map.empty[String, String])
    assertEquals(attrs(""), Map.empty[String, String])
  }

  test("empty segments from a trailing semicolon are ignored") {
    assertEquals(attrs("ID=a;;Name=b;"), Map("ID" -> "a", "Name" -> "b"))
  }

  test("bad percent escapes are errors") {
    List("Name=%ZZ", "Name=%2", "Name=%", "Name=ab%G1", "Name=100%").foreach(c9 => assert(attrError(c9).nonEmpty, c9))
  }

  test("an escape cut off by the end of the value is an error") {
    assert(attrError("Name=abc%4").nonEmpty)
  }

  test("invalid UTF-8 after decoding is an error") {
    assert(attrError("Name=%FF").nonEmpty)
    assert(attrError("Name=%C3").nonEmpty)
    assert(attrError("Name=%E2%82").nonEmpty)
  }

  test("a segment without equals is an error, as is an empty key") {
    assert(attrError("ID").nonEmpty)
    assert(attrError("ID=a;oops").nonEmpty)
    assert(attrError("=value").nonEmpty)
  }

  // ---- parseLine ----

  test("columns 4 and 5 become 0-based half-open") {
    val r = row(gff("NC_1", "gene", 201, 1400, "+", "ID=g"))
    assertEquals(r.span, span(200, 1400))
    assertEquals(r.sequence, seq("NC_1"))
    assertEquals(r.featureType, "gene")
    assertEquals(r.strand, Strand.Plus)
    assertEquals(r.attributes, Map("ID" -> "g"))
  }

  test("a single-base feature") {
    assertEquals(row(gff("s", "exon", 1, 1, "-", "ID=x")).span, span(0, 1))
  }

  test("blank, comment and directive lines give no row") {
    List("", "   ", "#comment", "##gff-version 3", "###", "##sequence-region s 1 10").foreach { l =>
      assertEquals(Gff3.parseLine(l), Right(None), l)
    }
  }

  test("strands: plus, minus, dot and question mark") {
    assertEquals(row(gff("s", "gene", 1, 5, "-", "ID=x")).strand, Strand.Minus)
    assertEquals(row(gff("s", "gene", 1, 5, ".", "ID=x")).strand, Strand.Unstranded)
    assertEquals(row(gff("s", "gene", 1, 5, "?", "ID=x")).strand, Strand.Unstranded)
  }

  test("an unknown strand is an error that names it") {
    val m = lineError(gff("s", "gene", 1, 5, "x", "ID=x"))
    assert(m.contains("x"), m)
    assert(lineError(gff("s", "gene", 1, 5, "", "ID=x")).nonEmpty)
    assert(lineError(gff("s", "gene", 1, 5, "+-", "ID=x")).nonEmpty)
  }

  test("start 0 is an error (1-based input)") {
    assert(lineError(gff("s", "gene", 0, 5, "+", "ID=x")).nonEmpty)
  }

  test("start greater than end is an error, start equal to end is a single base") {
    assert(lineError(gff("s", "gene", 6, 5, "+", "ID=x")).nonEmpty)
    assertEquals(row(gff("s", "gene", 5, 5, "+", "ID=x")).span, span(4, 5))
  }

  test("negative and non-integer coordinates are errors") {
    assert(lineError(gff("s", "gene", -3, 5, "+", "ID=x")).nonEmpty)
    assert(lineError("s\tt\tgene\tabc\t5\t.\t+\t.\tID=x").contains("abc"))
    assert(lineError("s\tt\tgene\t1\t5.5\t.\t+\t.\tID=x").nonEmpty)
    assert(lineError("s\tt\tgene\t1\t99999999999999999999\t.\t+\t.\tID=x").nonEmpty)
  }

  test("8 columns and 10 columns are errors") {
    val eight = List("s", "t", "gene", "1", "5", ".", "+", ".").mkString("\t")
    assert(lineError(eight).contains("8"), lineError(eight))
    assert(lineError(eight + "\tID=x\textra").contains("10"))
    assert(lineError("not a gff line").nonEmpty)
  }

  test("empty sequence name is an error") {
    assert(lineError(gff("", "gene", 1, 5, "+", "ID=x")).nonEmpty)
  }

  test("a bad attribute column makes the line an error") {
    assert(lineError(gff("s", "gene", 1, 5, "+", "ID=%ZZ")).nonEmpty)
  }

  test("a last column of a dot gives an empty map") {
    assertEquals(row(gff("s", "gene", 1, 5, "+", ".")).attributes, Map.empty[String, String])
  }

  test("a column count error wins over a bad coordinate") {
    assert(lineError("s\tt\tgene\t0\t5").contains("columns"))
  }
}
