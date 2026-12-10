package genomebrowser.cli.demo

import genomebrowser.cli.demo.DemoTestSupport.*
import genomebrowser.domain.annotation.Strand

class GenePickerSuite extends munit.FunSuite {

  private val p = PersonKey("p")

  private def scenario(
      key: String,
      query: GeneQuery,
      target: Target = Target.Gene
  ): Scenario = Scenario(key, "t", query, target, Post(p, scala.concurrent.duration.Duration.Zero, "x"), Nil)

  private def q(
      strand: Option[Strand] = None,
      minExons: Int = 0,
      products: List[String] = Nil,
      same: Option[String] = None
  ) = GeneQuery(strand, minExons, products, same)

  private def picked(scenarios: List[Scenario]) = GenePicker.pick(scenarios, tinyIndex, tiny)

  test("the first eligible candidate in catalog order is picked") {
    val (picks, skipped) = picked(List(scenario("a", q())))
    assertEquals(picks("a").id, "rna-XM_900001.1")
    assertEquals(skipped, Nil)
  }

  test("the strand and minimum exons filter candidates") {
    val (picks, _) = picked(
      List(
        scenario("minus", q(strand = Some(Strand.Minus))),
        scenario("two-plus", q(strand = Some(Strand.Plus), minExons = 2))
      )
    )
    assertEquals(picks("minus").id, "rna-XM_900003.1")
    assertEquals(picks("two-plus").id, "rna-XM_900001.1")
  }

  test("genes are not reused while an unused one is available") {
    val (picks, _) = picked(List.fill(3)(q()).zipWithIndex.map { case (query, i) => scenario(s"s$i", query) })
    val genes = picks.values.map(_.gene.map(_.id)).toList
    assertEquals(genes.distinct.size, 3)
  }

  test("the same gene is reused when no unused one is left") {
    val (picks, skipped) = picked(List.tabulate(6)(i => scenario(s"s$i", q(strand = Some(Strand.Minus)))))
    assertEquals(picks.size, 6)
    assertEquals(skipped, Nil)
    assertEquals(picks.values.map(_.id).toSet, Set("rna-XM_900003.1"))
  }

  test("sameGeneAs reuses the earlier pick") {
    val (picks, _) = picked(
      List(
        scenario("a", q(strand = Some(Strand.Minus), minExons = 3), Target.Exon(1)),
        scenario("b", q(same = Some("a")), Target.Intron(1))
      )
    )
    assertEquals(picks("b"), picks("a"))
  }

  test("sameGeneAs of a skipped scenario is skipped with a reason") {
    val (picks, skipped) = picked(List(scenario("a", q(minExons = 99)), scenario("b", q(same = Some("a")))))
    assert(picks.isEmpty)
    assertEquals(skipped.map(_._1), List("a", "b"))
    assert(skipped(1)._2.contains("a was skipped"), skipped(1)._2)
  }

  test("sameGeneAs of an unknown scenario is skipped") {
    val (picks, skipped) = picked(List(scenario("b", q(same = Some("nope")))))
    assert(picks.isEmpty)
    assertEquals(skipped.map(_._1), List("b"))
  }

  test("sameGeneAs is skipped when the target does not exist on the earlier gene") {
    val index = gff(("g1", "X1", "alpha", "+", List((101, 200), (301, 400))))
    val (picks, skipped) = GenePicker.pick(
      List(scenario("a", q(), Target.Exon(2)), scenario("b", q(same = Some("a")), Target.Exon(3))),
      index,
      assemblyWith(5000)
    )
    assertEquals(picks.keySet, Set("a"))
    assertEquals(skipped.map(_._1), List("b"))
    assert(skipped.head._2.contains("target does not exist"), skipped.head._2)
  }

  test("a target that does not fit rules a candidate out") {
    // Exon 3 exists only on XM_900001 (plus) and XM_900003 (minus); XM_900005 has two exons
    val (picks, _) = picked(List(scenario("a", q(strand = Some(Strand.Plus)), Target.Exon(3))))
    assertEquals(picks("a").exons.size, 3)
  }

  test("no match gives a skipped reason rather than an error") {
    val (picks, skipped) = picked(List(scenario("a", q(minExons = 50))))
    assert(picks.isEmpty)
    assertEquals(skipped.map(_._1), List("a"))
    assert(skipped.head._2.nonEmpty)
  }

  test("candidates exclude partial and unstranded transcripts and those off the catalog") {
    val index = gff(
      ("g1", "X1", "alpha", ".", List((101, 200), (301, 400))),
      ("g2", "X2", "beta", "+", List((501, 600), (701, 800)))
    )
    val (picks, _) = GenePicker.pick(List(scenario("a", q())), index, assemblyWith(1000))
    assertEquals(picks("a").id, "rna-X2")
    val (picks2, skipped2) = GenePicker.pick(List(scenario("a", q())), index, tiny)
    assert(picks2.isEmpty)
    assertEquals(skipped2.map(_._1), List("a"))
  }

  test("product prefixes are tried in order, case-insensitively, over catalog order") {
    val index = gff(
      ("g1", "X1", "Alpha protein", "+", List((101, 200), (301, 400))),
      ("g2", "X2", "Beta protein", "+", List((501, 600), (701, 800))),
      ("g3", "X3", "Gamma protein", "+", List((901, 1000), (1101, 1200)))
    )
    val a = assemblyWith(5000)
    def pickWith(products: List[String]) =
      GenePicker.pick(List(scenario("a", q(products = products))), index, a)._1("a").id
    assertEquals(pickWith(Nil), "rna-X1")
    assertEquals(pickWith(List("gamma")), "rna-X3")
    assertEquals(pickWith(List("BETA", "gamma")), "rna-X2")
    assertEquals(pickWith(List("zzz", "GAMMA")), "rna-X3")
    assertEquals(pickWith(List("zzz")), "rna-X1") // falls back to the first unused
  }

  test("an already used gene is skipped for a preferred product only if an unused one exists") {
    val index = gff(
      ("g1", "X1", "Alpha protein", "+", List((101, 200), (301, 400))),
      ("g2", "X2", "Beta protein", "+", List((501, 600), (701, 800)))
    )
    val a = assemblyWith(5000)
    val (picks, _) = GenePicker.pick(
      List(scenario("a", q(products = List("alpha"))), scenario("b", q(products = List("alpha")))),
      index,
      a
    )
    assertEquals(picks("a").id, "rna-X1")
    assertEquals(picks("b").id, "rna-X2") // gene g1 is used; fresh candidate wins over the preferred product
    val (picks3, _) = GenePicker.pick(
      List(scenario("a", q(products = List("alpha"))), scenario("b", q()), scenario("c", q(products = List("alpha")))),
      index,
      a
    )
    assertEquals(picks3("c").id, "rna-X1") // none unused: first eligible
  }

  test("picks are deterministic") {
    val scenarios = DemoScript.scenarios
    assertEquals(picked(scenarios), picked(scenarios))
  }

  test("the demo script picks the expected transcripts on the tiny fixture") {
    val (picks, skipped) = picked(DemoScript.scenarios)
    assertEquals(skipped, Nil)
    assertEquals(
      picks.view.mapValues(_.id).toMap,
      Map(
        "gene-model" -> "rna-XM_900001.1",
        "exon-minus" -> "rna-XM_900003.1",
        "intron-junction" -> "rna-XM_900003.1",
        "primer-table" -> "rna-XM_900005.1",
        "snp" -> "rna-XM_900005.1",
        "promoter" -> "rna-XM_900001.1",
        "departed" -> "rna-XM_900001.1",
        "long-thread" -> "rna-XM_900001.1"
      )
    )
  }

  private val topLevelLines = List(
    "##gff-version 3",
    "SEQ1\tt\tmRNA\t101\t400\t.\t+\t.\tID=rna-T1;Name=T1",
    "SEQ1\tt\texon\t101\t200\t.\t+\t.\tID=e1;Parent=rna-T1",
    "SEQ1\tt\texon\t301\t400\t.\t+\t.\tID=e2;Parent=rna-T1",
    "SEQ1\tt\tgene\t501\t900\t.\t+\t.\tID=gene-G2;Name=G2;gene=G2",
    "SEQ1\tt\tmRNA\t501\t900\t.\t+\t.\tID=rna-T2;Parent=gene-G2;Name=T2;gene=G2",
    "SEQ1\tt\texon\t501\t600\t.\t+\t.\tID=e3;Parent=rna-T2;gene=G2",
    "SEQ1\tt\texon\t801\t900\t.\t+\t.\tID=e4;Parent=rna-T2;gene=G2"
  )
  private lazy val topLevel =
    genomebrowser.domain.annotation.AnnotationIndex.build(topLevelLines).toOption.get

  List[Target](Target.Transcript).foreach { t =>
    test(s"a top-level mRNA (no gene parent) is not picked for target $t") {
      val (picks, skipped) = GenePicker.pick(List(scenario("a", q(), t)), topLevel, assemblyWith(5000))
      assertEquals(picks.get("a").map(_.id), Some("rna-T2"))
      assertEquals(skipped, Nil)
    }
  }

  test("with only a top-level mRNA the scenario is skipped for a transcript target") {
    val only = genomebrowser.domain.annotation.AnnotationIndex.build(topLevelLines.take(4)).toOption.get
    val (picks, skipped) = GenePicker.pick(List(scenario("a", q(), Target.Transcript)), only, assemblyWith(5000))
    assert(picks.isEmpty)
    assertEquals(skipped.map(_._1), List("a"))
  }

  test("the skip reason names the strand, the exon count and the target") {
    val (_, s1) = picked(List(scenario("a", q(strand = Some(Strand.Minus), minExons = 7))))
    assertEquals(s1.head._2, "no mRNA on the minus strand with at least 7 exons has the target")
    val (_, s2) = picked(List(scenario("a", q(strand = Some(Strand.Plus), minExons = 9))))
    assertEquals(s2.head._2, "no mRNA on the plus strand with at least 9 exons has the target")
    val (_, s3) = picked(List(scenario("a", q(minExons = 9))))
    assertEquals(s3.head._2, "no mRNA on either strand with at least 9 exons has the target")
  }
}
