package genomebrowser.domain.annotation

import genomebrowser.domain.annotation.AnnotationTestSupport.*
import munit.FunSuite

class AnnotationIndexSuite extends FunSuite {

  private def host(index: AnnotationIndex, id: String): ExonHost =
    index.host(id).getOrElse(fail(s"no host $id"))

  test("the tiny fixture has 4 genes and 5 hosts") {
    assertEquals(tinyIndex.geneCount, 4)
    assertEquals(tinyIndex.hostCount, 5)
    assertEquals(tinyIndex.hosts.size, 5)
  }

  test("the tiny fixture: gene details") {
    val g = tinyIndex.gene("gene-LOC900001").getOrElse(fail("no gene"))
    assertEquals(g.span, span(200, 1400))
    assertEquals(g.strand, Strand.Plus)
    assertEquals(g.name, "orxA")
    assertEquals(g.geneDbId, Some("900001"))
    assertEquals(g.sequence, seq("NC_000001.1"))
    assertEquals(g.featureType, "gene")
    assertEquals(tinyIndex.gene("gene-LOC900002").map(_.strand), Some(Strand.Minus))
  }

  test("the tiny fixture: hosts are not genes and genes are not hosts") {
    assertEquals(tinyIndex.gene("rna-XM_900001.1"), None)
    assertEquals(tinyIndex.host("gene-LOC900001"), None)
  }

  test("the tiny fixture: region rows are skipped") {
    assertEquals(tinyIndex.gene("NC_000001.1:1..5000"), None)
    assertEquals(tinyIndex.host("NC_000001.1:1..5000"), None)
  }

  test("the tiny fixture: transcript details") {
    val h = host(tinyIndex, "rna-XM_900003.1")
    assertEquals(h.name, "XM_900003.1")
    assertEquals(h.featureType, "mRNA")
    assertEquals(h.parent, Some("gene-LOC900002"))
    assertEquals(h.gene.map(_.id), Some("gene-LOC900002"))
    assertEquals(h.gene.map(_.name), Some("orxB"))
    assertEquals(h.span, span(1100, 2300))
    assertEquals(h.partial, false)
    assertEquals(h.product, None)
    assertEquals(h.sequence, seq("NC_000001.1"))
  }

  test("an exon listed before its parent is still grouped") {
    val index = build(
      gff("s", "exon", 11, 20, "+", "ID=e1;Parent=t"),
      gff("s", "mRNA", 1, 30, "+", "ID=t;Parent=g;Name=T"),
      gff("s", "exon", 1, 5, "+", "ID=e0;Parent=t"),
      gff("s", "gene", 1, 30, "+", "ID=g;Name=G")
    )
    assertEquals(host(index, "t").exons, Vector(span(0, 5), span(10, 20)))
    assertEquals(host(index, "t").gene.map(_.id), Some("g"))
  }

  test("a multi-Parent exon goes to every parent") {
    val index = build(
      gff("s", "gene", 1, 100, "+", "ID=g"),
      gff("s", "mRNA", 1, 100, "+", "ID=t1;Parent=g"),
      gff("s", "mRNA", 1, 100, "+", "ID=t2;Parent=g"),
      gff("s", "exon", 1, 10, "+", "ID=shared;Parent=t1,t2"),
      gff("s", "exon", 51, 60, "+", "ID=only2;Parent=t2")
    )
    assertEquals(host(index, "t1").exons, Vector(span(0, 10)))
    assertEquals(host(index, "t2").exons, Vector(span(0, 10), span(50, 60)))
  }

  test("an exon without a Parent is ignored") {
    val index = build(gff("s", "gene", 1, 10, "+", "ID=g"), gff("s", "exon", 1, 5, "+", "ID=e"))
    assertEquals(index.hostCount, 0)
  }

  test("an exon of an unknown parent creates no host") {
    val index = build(gff("s", "exon", 1, 5, "+", "ID=e;Parent=missing"))
    assertEquals(index.hostCount, 0)
    assertEquals(index.geneCount, 0)
  }

  test("a feature without exons is a gene when top level and nothing when it has a parent") {
    val index = build(
      gff("s", "gene", 1, 10, "+", "ID=g"),
      gff("s", "mRNA", 1, 10, "+", "ID=t;Parent=g")
    )
    assertEquals(index.geneCount, 1)
    assertEquals(index.hostCount, 0)
    assertEquals(index.gene("t"), None)
  }

  test("a duplicate non-exon ID is dropped altogether") {
    val index = build(
      gff("s", "gene", 1, 100, "+", "ID=g"),
      gff("s", "mRNA", 1, 50, "+", "ID=t;Parent=g"),
      gff("s", "exon", 1, 10, "+", "ID=e1;Parent=t"),
      gff("s", "mRNA", 51, 100, "+", "ID=t;Parent=g"),
      gff("s", "exon", 51, 60, "+", "ID=e2;Parent=t"),
      gff("s", "gene", 200, 300, "+", "ID=dup"),
      gff("s", "gene", 400, 500, "+", "ID=dup")
    )
    assertEquals(index.host("t"), None)
    assertEquals(index.gene("dup"), None)
    assertEquals(index.gene("g").map(_.id), Some("g"))
    assertEquals(index.geneCount, 1)
    assertEquals(index.hostCount, 0)
  }

  test("duplicate exon IDs are not dropped (exons repeat per parent)") {
    val index = build(
      gff("s", "gene", 1, 100, "+", "ID=g"),
      gff("s", "mRNA", 1, 100, "+", "ID=t;Parent=g"),
      gff("s", "exon", 1, 10, "+", "ID=same;Parent=t"),
      gff("s", "exon", 51, 60, "+", "ID=same;Parent=t")
    )
    assertEquals(host(index, "t").exons.size, 2)
  }

  test("the tiny fixture's cDNA_match record (UUID ID, no Parent) is not a gene or a host") {
    val uuid = "6f1c2a3e-8b7d-4e5f-9a10-2c3d4e5f6a7b"
    assertEquals(tinyIndex.gene(uuid), None)
    assertEquals(tinyIndex.host(uuid), None)
    assertEquals(tinyIndex.geneCount, 4)
  }

  test("every alignment type is skipped: parentless, multi-row and with a Parent") {
    AlignmentTypes.All.foreach { t =>
      val index = build(
        gff("s", "gene", 1, 1000, "+", "ID=g"),
        gff("s", "mRNA", 1, 1000, "+", "ID=t;Parent=g"),
        gff("s", "exon", 1, 1000, "+", "ID=e;Parent=t"),
        gff("s", t, 1, 100, "+", s"ID=single-$t"),
        gff("s", t, 200, 300, "+", s"ID=multi-$t"),
        gff("s", t, 400, 500, "+", s"ID=multi-$t"),
        gff("s", t, 600, 700, "+", s"ID=child-$t;Parent=g")
      )
      assertEquals(index.geneCount, 1, t)
      assertEquals(index.hostCount, 1, t)
      List(s"single-$t", s"multi-$t", s"child-$t").foreach { id =>
        assertEquals(index.gene(id), None, id)
        assertEquals(index.host(id), None, id)
      }
    }
  }

  test("AlignmentTypes lists nine distinct types") {
    assertEquals(AlignmentTypes.All.size, 9)
    assertEquals(AlignmentTypes.Set, AlignmentTypes.All.toSet)
    assertEquals(AlignmentTypes.Set.size, 9)
  }

  test("CDS, cDNA_match, match, match_part and region rows are ignored") {
    val index = build(
      gff("s", "gene", 1, 100, "+", "ID=g"),
      gff("s", "mRNA", 1, 100, "+", "ID=t;Parent=g"),
      gff("s", "exon", 1, 100, "+", "ID=e;Parent=t"),
      gff("s", "CDS", 1, 100, "+", "ID=cds-1;Parent=t"),
      gff("s", "cDNA_match", 1, 100, "+", "ID=m1"),
      gff("s", "match", 1, 100, "+", "ID=m2"),
      gff("s", "match_part", 1, 100, "+", "ID=m3;Parent=m2"),
      gff("s", "region", 1, 100, "+", "ID=r1")
    )
    assertEquals(index.geneCount, 1)
    assertEquals(index.hostCount, 1)
    List("cds-1", "m1", "m2", "m3", "r1").foreach(id => assertEquals(index.gene(id), None, id))
  }

  test("an exon-typed Parent line in a CDS row is not counted as an exon") {
    val index = build(
      gff("s", "gene", 1, 100, "+", "ID=g"),
      gff("s", "mRNA", 1, 100, "+", "ID=t;Parent=g"),
      gff("s", "CDS", 1, 100, "+", "ID=c;Parent=t")
    )
    assertEquals(index.hostCount, 0)
  }

  test("the top-level ancestor is found through two levels") {
    val index = build(
      gff("s", "gene", 1, 100, "+", "ID=g;Name=G"),
      gff("s", "mRNA", 1, 100, "+", "ID=t1;Parent=g"),
      gff("s", "primary_transcript", 1, 100, "+", "ID=pt;Parent=t1"),
      gff("s", "exon", 1, 10, "+", "ID=e;Parent=pt")
    )
    assertEquals(host(index, "pt").gene.map(_.id), Some("g"))
    assertEquals(host(index, "pt").parent, Some("t1"))
  }

  test("a missing ancestor gives a host without a gene") {
    val index = build(
      gff("s", "mRNA", 1, 100, "+", "ID=t;Parent=nowhere"),
      gff("s", "exon", 1, 10, "+", "ID=e;Parent=t")
    )
    assertEquals(host(index, "t").gene, None)
    assertEquals(host(index, "t").parent, Some("nowhere"))
  }

  test("a Parent cycle does not hang and gives no gene") {
    val index = build(
      gff("s", "mRNA", 1, 100, "+", "ID=a;Parent=b"),
      gff("s", "mRNA", 1, 100, "+", "ID=b;Parent=a"),
      gff("s", "exon", 1, 10, "+", "ID=e;Parent=a")
    )
    assertEquals(host(index, "a").gene, None)
  }

  test("a top-level pseudogene with exons is both a gene and a host") {
    val index = build(
      gff("s", "pseudogene", 1, 100, "-", "ID=ps;Name=P;gene=P"),
      gff("s", "exon", 1, 10, "-", "ID=e1;Parent=ps"),
      gff("s", "exon", 51, 60, "-", "ID=e2;Parent=ps")
    )
    assertEquals(index.gene("ps").map(_.featureType), Some("pseudogene"))
    val h = host(index, "ps")
    assertEquals(h.parent, None)
    assertEquals(h.gene.map(_.id), Some("ps"))
    assertEquals(h.exons, Vector(span(50, 60), span(0, 10)))
  }

  test("name fallbacks: gene, then Name, then ID; transcript_id, then Name, then ID") {
    val index = build(
      gff("s", "gene", 1, 10, "+", "ID=g1;Name=n1;gene=attr1"),
      gff("s", "gene", 1, 10, "+", "ID=g2;Name=n2"),
      gff("s", "gene", 1, 10, "+", "ID=g3"),
      gff("s", "mRNA", 1, 10, "+", "ID=t1;Parent=g1;Name=tn;transcript_id=tid"),
      gff("s", "mRNA", 1, 10, "+", "ID=t2;Parent=g1;Name=tn"),
      gff("s", "mRNA", 1, 10, "+", "ID=t3;Parent=g1"),
      gff("s", "exon", 1, 10, "+", "ID=e1;Parent=t1"),
      gff("s", "exon", 1, 10, "+", "ID=e2;Parent=t2"),
      gff("s", "exon", 1, 10, "+", "ID=e3;Parent=t3")
    )
    assertEquals(index.gene("g1").map(_.name), Some("attr1"))
    assertEquals(index.gene("g2").map(_.name), Some("n2"))
    assertEquals(index.gene("g3").map(_.name), Some("g3"))
    assertEquals(host(index, "t1").name, "tid")
    assertEquals(host(index, "t2").name, "tn")
    assertEquals(host(index, "t3").name, "t3")
  }

  test("partial=true, product and Dbxref GeneID are read") {
    val index = build(
      gff("s", "gene", 1, 10, "+", "ID=g;Dbxref=GeneID:42,HGNC:1"),
      gff("s", "mRNA", 1, 10, "+", "ID=t;Parent=g;partial=true;product=hypothetical%20protein%2C%20x"),
      gff("s", "mRNA", 1, 10, "+", "ID=u;Parent=g;partial=false"),
      gff("s", "exon", 1, 10, "+", "ID=e;Parent=t"),
      gff("s", "exon", 1, 10, "+", "ID=f;Parent=u")
    )
    assertEquals(index.gene("g").flatMap(_.geneDbId), Some("42"))
    assertEquals(host(index, "t").partial, true)
    assertEquals(host(index, "t").product, Some("hypothetical protein, x"))
    assertEquals(host(index, "u").partial, false)
  }

  test("a gene without a GeneID Dbxref has no geneDbId") {
    val index = build(gff("s", "gene", 1, 10, "+", "ID=g;Dbxref=taxon:1"))
    assertEquals(index.gene("g").flatMap(_.geneDbId), None)
  }

  test("a row without an ID is ignored") {
    val index = build(gff("s", "gene", 1, 10, "+", "Name=x"))
    assertEquals(index.geneCount, 0)
  }

  test("##FASTA stops the scan, even before a malformed line") {
    val index = build(
      gff("s", "gene", 1, 10, "+", "ID=g"),
      "##FASTA",
      gff("s", "gene", 1, 10, "+", "ID=after"),
      "not a gff line",
      ">s",
      "ACGT"
    )
    assertEquals(index.geneCount, 1)
    assertEquals(index.gene("after"), None)
  }

  test("##FASTA stops the scan when it is the first line") {
    assertEquals(build("##FASTA", gff("s", "gene", 1, 10, "+", "ID=g")).geneCount, 0)
  }

  test("comments, directives and blank lines are skipped") {
    val index = build("##gff-version 3", "# a comment", "", gff("s", "gene", 1, 10, "+", "ID=g"), "###")
    assertEquals(index.geneCount, 1)
  }

  test("an empty input gives an empty index") {
    val index = build()
    assertEquals((index.geneCount, index.hostCount), (0, 0))
  }

  test("GffError carries the 1-based line number, counting comments and blanks") {
    val lines = List(
      "##gff-version 3",
      "",
      gff("s", "gene", 1, 10, "+", "ID=g"),
      "# comment",
      gff("s", "gene", 0, 10, "+", "ID=bad"),
      gff("s", "gene", 1, 10, "+", "ID=later")
    )
    AnnotationIndex.build(lines) match {
      case Left(GffError(line, message)) =>
        assertEquals(line, 5L)
        assert(message.nonEmpty)
      case other => fail(s"expected an error, got $other")
    }
  }

  test("GffError on the first line is line 1, and the first error wins") {
    val result = AnnotationIndex.build(List("only\ttwo", gff("s", "gene", 0, 1, "+", "ID=x")))
    assertEquals(result.left.map(_.line), Left(1L))
  }

  test("a malformed line after the last good one still fails the whole build") {
    val result = AnnotationIndex.build(List(gff("s", "gene", 1, 10, "+", "ID=g"), "junk"))
    assertEquals(result.left.map(_.line), Left(2L))
  }

  test("the line number works for a lazy one-shot iterator") {
    val result = AnnotationIndex.build(Iterator("#a", "#b", "junk"))
    assertEquals(result.left.map(_.line), Left(3L))
  }

  test("unstranded hosts keep their exons in ascending order") {
    val index = build(
      gff("s", "gene", 1, 100, ".", "ID=g"),
      gff("s", "ncRNA", 1, 100, ".", "ID=t;Parent=g"),
      gff("s", "exon", 51, 60, ".", "ID=e2;Parent=t"),
      gff("s", "exon", 1, 10, ".", "ID=e1;Parent=t")
    )
    assertEquals(host(index, "t").exons, Vector(span(0, 10), span(50, 60)))
    assertEquals(host(index, "t").strand, Strand.Unstranded)
  }

  test("a duplicated exon row with the same span and parent keeps one copy, on both strands") {
    List("+", "-").foreach { strand =>
      val index = build(
        gff("s", "gene", 1, 100, strand, "ID=g"),
        gff("s", "mRNA", 1, 100, strand, "ID=t;Parent=g"),
        gff("s", "exon", 1, 10, strand, "ID=e1;Parent=t"),
        gff("s", "exon", 1, 10, strand, "ID=e1b;Parent=t"),
        gff("s", "exon", 51, 60, strand, "ID=e2;Parent=t"),
        gff("s", "exon", 51, 60, strand, "ID=e2;Parent=t")
      )
      val h = host(index, "t")
      assertEquals(h.exons.size, 2, strand)
      assertEquals(h.exons.distinct, h.exons, strand)
      assertEquals(h.exons.toSet, Set(span(0, 10), span(50, 60)), strand)
    }
  }

  test("a duplicated exon via a multi-Parent row does not repeat under one parent") {
    val index = build(
      gff("s", "gene", 1, 100, "+", "ID=g"),
      gff("s", "mRNA", 1, 100, "+", "ID=t;Parent=g"),
      gff("s", "exon", 1, 10, "+", "ID=e1;Parent=t,t")
    )
    assertEquals(host(index, "t").exons, Vector(span(0, 10)))
  }
}
