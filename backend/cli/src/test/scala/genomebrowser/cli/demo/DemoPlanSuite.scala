package genomebrowser.cli.demo

import genomebrowser.cli.demo.DemoTestSupport.*
import genomebrowser.domain.catalog.Accession
import genomebrowser.domain.comments.{CommentId, ThreadId}

import java.util.UUID
import scala.concurrent.duration.*

class DemoPlanSuite extends munit.FunSuite {

  private lazy val plan: DemoPlan = DemoPlan.build(tiny, tinyIndex).fold(es => fail(es.mkString("; ")), identity)
  private def thread(key: String): PlannedThread = plan.threads.find(_.scenario == key).get

  private val p1 = PersonKey("p1")
  private val p2 = PersonKey("p2")
  private val people = List(DemoPerson(p1, "P One"), DemoPerson(p2, "P Two"))

  private def sc(
      key: String = "s",
      text: String = "A body.",
      title: String = "A title",
      target: Target = Target.Gene,
      steps: List[Step] = Nil,
      at: FiniteDuration = 1.hour,
      query: GeneQuery = GeneQuery(None, 0, Nil, None),
      by: PersonKey = p1,
      edits: List[(FiniteDuration, String)] = Nil
  ): Scenario = Scenario(key, title, query, target, Post(by, at, text, edits), steps)

  private def r(key: String, by: PersonKey, at: FiniteDuration, text: String = "Reply."): Step =
    Step.Reply(key, Post(by, at, text))

  private def build(scenarios: Scenario*) = DemoPlan.build(tiny, tinyIndex, scenarios.toList, people)

  private def assertError(result: Either[List[String], DemoPlan], fragment: String)(implicit
      loc: munit.Location
  ): Unit =
    result match {
      case Left(es) => assert(es.exists(_.contains(fragment)), s"expected '$fragment' in ${es.mkString("; ")}")
      case Right(_) => fail(s"expected an error containing '$fragment'")
    }

  // --- the real script on the tiny fixture

  test("the demo plan on the tiny fixture has 8 threads and 30 comments and skips nothing") {
    assertEquals(plan.threads.size, 8)
    assertEquals(plan.skipped, Nil)
    val comments = plan.threads.size + plan.threads.flatMap(_.events).count(_.isInstanceOf[PlannedEvent.Reply])
    assertEquals(comments, 30)
    assertEquals(plan.set.id, tinySet)
  }

  test("each scenario picks the expected span, label and claim") {
    val expected = List(
      ("gene-model", 200L, 1400L, Some("gene orxA")),
      ("exon-minus", 2100L, 2300L, Some("exon 1 of transcript XM_900003.1 (gene orxB)")),
      ("intron-junction", 1800L, 2100L, Some("intron 1 of transcript XM_900003.1 (gene orxB)")),
      ("primer-table", 2800L, 3000L, Some("exon 2 of transcript XM_900005.1 (gene orxD)")),
      ("snp", 2900L, 2901L, None),
      ("promoter", 0L, 100L, None),
      ("departed", 200L, 1400L, Some("transcript XM_900001.1 (gene orxA)")),
      ("long-thread", 200L, 1400L, Some("gene orxA"))
    )
    expected.foreach { case (key, start, end, label) =>
      val t = thread(key)
      assertEquals((t.request.start, t.request.end), (start, end), key)
      assertEquals(t.featureLabel, label, key)
      assertEquals(t.request.feature.isDefined, label.isDefined, key)
    }
  }

  test("sequences, loci and request bodies come from the catalog and the rendered text") {
    val exon = thread("exon-minus")
    assertEquals(exon.request.sequence.value, "NC_000001.1")
    assertEquals(exon.locus, "1:2101–2300")
    assertEquals(thread("snp").locus, "2:2901")
    assertEquals(thread("primer-table").request.sequence.value, "NC_000002.1")
    assertEquals(thread("promoter").locus, "1:1–100")
    assertEquals(exon.title, "Counting exons on the minus strand (orxB)")
    assert(exon.request.body.value.contains("exon 1 of"))
    assert(exon.request.body.value.contains("1:2101–2300"))
    assert(!exon.request.body.value.contains("{"))
    assertEquals(exon.request.assembly, tiny.accession)
  }

  test("no rendered text keeps a placeholder") {
    plan.threads.foreach { t =>
      assert(!t.title.contains("{"), t.title)
      assert(!t.request.body.value.contains("{"), t.request.body.value)
      t.events.foreach {
        case PlannedEvent.Reply(_, _, b, _)   => assert(!b.value.contains("{"), b.value)
        case PlannedEvent.Edit(_, _, _, b, _) => assert(!b.value.contains("{"), b.value)
        case _                                => ()
      }
    }
  }

  test("the NCBI link uses the gene id from the annotation") {
    assert(thread("gene-model").request.body.value.contains("https://www.ncbi.nlm.nih.gov/gene/900001"))
    assert(thread("departed").request.body.value.contains("https://www.ncbi.nlm.nih.gov/gene/900001"))
  }

  test("the exon thread and the intron thread touch without overlapping; the base is nested in the exon") {
    val exon = thread("exon-minus").request
    val intron = thread("intron-junction").request
    assertEquals(intron.end, exon.start)
    assertEquals(intron.sequence, exon.sequence)
    val exon2 = thread("primer-table").request
    val snp = thread("snp").request
    assertEquals(snp.sequence, exon2.sequence)
    assert(snp.start >= exon2.start && snp.end <= exon2.end)
    assertEquals(snp.end - snp.start, 1L)
  }

  test("thread ids are unique and events are ordered by time inside every thread") {
    assertEquals(plan.threads.map(_.request.id).distinct.size, 8)
    plan.threads.foreach { t =>
      val times = t.at :: t.events.map(_.at)
      assertEquals(times, times.sorted, t.scenario)
      assertEquals(times.distinct, times, t.scenario)
      times.foreach(x => assert(x >= Duration.Zero && x < DemoScript.Span))
    }
    val commentIds = plan.threads.flatMap(_.events.collect { case PlannedEvent.Reply(id, _, _, _) => id })
    assertEquals(commentIds.distinct, commentIds)
  }

  test("snp: a reply is hidden and a later reply still appears") {
    val events = thread("snp").events
    val hideIx = events.indexWhere(_.isInstanceOf[PlannedEvent.Hide])
    assert(hideIx >= 0)
    assertEquals(events(hideIx).asInstanceOf[PlannedEvent.Hide].target, CommentRef.ReplyRef("r1"))
    val after = events.drop(hideIx + 1)
    assert(after.exists(_.isInstanceOf[PlannedEvent.Reply]), "a visible reply after the hide")
    val replyId = events.collect { case PlannedEvent.Reply(id, _, _, _) => id }
    assertEquals(replyId.size, 3)
  }

  test("promoter: the opener is deleted by its author after replies") {
    val t = thread("promoter")
    val delete = t.events.collectFirst { case d: PlannedEvent.Delete => d }.get
    assertEquals(delete.target, CommentRef.Opener)
    assertEquals(delete.by, t.author)
    assert(t.events.takeWhile(_ != delete).exists(_.isInstanceOf[PlannedEvent.Reply]))
  }

  test("departed: the account deletion is the last event") {
    val t = thread("departed")
    assertEquals(t.events.last, PlannedEvent.DeleteAccount(PersonKey("dana"), 19.days + 12.hours))
  }

  test("edits create increasing revisions starting at 2, by the author") {
    val gm = thread("gene-model")
    val edits = gm.events.collect { case e: PlannedEvent.Edit => e }
    assertEquals(edits.map(_.revision.value), List(2, 3))
    assertEquals(edits.map(_.by).distinct, List(PersonKey("aiko")))
    assertEquals(edits.map(_.target).distinct, List(CommentRef.ReplyRef("r1")))
    val opener = thread("exon-minus").events.collect { case e: PlannedEvent.Edit => e }
    assertEquals(opener.map(e => (e.target, e.revision.value)), List((CommentRef.Opener, 2)))
  }

  test("long thread: last activity is about a day before the end of the span") {
    val last = thread("long-thread").events.map(_.at).max
    val gap = DemoScript.Span - last
    assert(gap > 20.hours && gap < 2.days, gap.toString)
  }

  test("deletes in the plan are always by the comment's author") {
    plan.threads.foreach { t =>
      val authors: Map[CommentRef, PersonKey] =
        Map[CommentRef, PersonKey](CommentRef.Opener -> t.author) ++ DemoScript.scenarios
          .find(_.key == t.scenario)
          .get
          .steps
          .collect { case Step.Reply(k, post) => (CommentRef.ReplyRef(k): CommentRef) -> post.by }
      t.events.collect { case d: PlannedEvent.Delete => d }.foreach(d => assertEquals(authors(d.target), d.by))
    }
  }

  test("every planned claim resolves against the index") {
    import genomebrowser.domain.comments.FeatureResolution
    import genomebrowser.domain.Span
    plan.threads.foreach { t =>
      t.request.feature.foreach { claim =>
        val span = Span.from(t.request.start, t.request.end).toOption.get
        val resolved = FeatureResolution.resolve(tinyIndex, claim, t.request.sequence, span)
        assertEquals(resolved.map(_.label).toOption, t.featureLabel, t.scenario)
      }
    }
  }

  test("building is deterministic") {
    assertEquals(DemoPlan.build(tiny, tinyIndex), DemoPlan.build(tiny, tinyIndex))
  }

  // --- ids

  private val acc = tiny.accession
  private def uuid(s: String) = UUID.fromString(s)

  test("ids are deterministic, version 3 and tied to accession and scenario") {
    assertEquals(DemoPlan.threadId(acc, "snp"), DemoPlan.threadId(acc, "snp"))
    assertNotEquals(DemoPlan.threadId(acc, "snp"), DemoPlan.threadId(acc, "promoter"))
    val other = Accession.from("GCF_000000002.1").toOption.get
    assertNotEquals(DemoPlan.threadId(other, "snp"), DemoPlan.threadId(acc, "snp"))
    assertNotEquals(DemoPlan.commentId(other, "snp", "r1"), DemoPlan.commentId(acc, "snp", "r1"))
    assertNotEquals(DemoPlan.commentId(acc, "snp", "r1"), DemoPlan.commentId(acc, "snp", "r2"))
    assertNotEquals(DemoPlan.commentId(acc, "snp", "r1").value, DemoPlan.threadId(acc, "snp").value)
    assertEquals(DemoPlan.threadId(acc, "snp").value.version, 3)
  }

  test("ids are pinned so the namespace cannot change by accident") {
    assertEquals(DemoPlan.threadId(acc, "gene-model"), ThreadId(uuid("ce2c1863-981f-30ed-a909-deaea9103ecd")))
    assertEquals(DemoPlan.commentId(acc, "gene-model", "r1"), CommentId(uuid("c7af44ef-ddfa-31fa-8ded-d0bff74f96fe")))
    assertEquals(DemoPlan.commentId(acc, "long-thread", "r6"), CommentId(uuid("2f6041ce-d7aa-3c76-905b-582c68d5292d")))
  }

  test("the plan uses those ids") {
    assertEquals(thread("gene-model").request.id, DemoPlan.threadId(acc, "gene-model"))
    val ids = thread("gene-model").events.collect { case PlannedEvent.Reply(id, _, _, _) => id }
    assertEquals(ids, List("r1", "r2", "r3").map(DemoPlan.commentId(acc, "gene-model", _)))
  }

  // --- skipping and plan errors

  test("a scenario without a suitable gene is skipped, not an error") {
    val result = build(sc("ok"), sc("none", query = GeneQuery(None, 99, Nil, None)))
    val plan = result.toOption.get
    assertEquals(plan.threads.map(_.scenario), List("ok"))
    assertEquals(plan.skipped.map(_._1), List("none"))
  }

  test("an assembly without a default set is an error") {
    assertError(DemoPlan.build(tiny.copy(annotationSets = Nil), tinyIndex), "no default annotation set")
  }

  test("a minimal custom scenario plans fine") {
    val t = build(sc()).toOption.get.threads.head
    assertEquals(t.author, p1)
    assertEquals(t.at, 1.hour)
  }

  test("unknown placeholder") {
    assertError(build(sc(text = "see {bogus}")), "unknown placeholder {bogus}")
    assertError(build(sc(title = "about {nope}")), "unknown placeholder {nope}")
    assertError(build(sc(steps = List(r("r1", p2, 2.hours, "x {zzz}")))), "unknown placeholder {zzz}")
    assertError(build(sc(edits = List(3.hours -> "edited {zzz}"))), "unknown placeholder {zzz}")
  }

  test("a link outside the allowed hosts") {
    assertError(build(sc(text = "[x](https://evil.example/)")), "link not allowed: https://evil.example/")
    assertError(build(sc(text = "[x](http://vectorbase.org/)")), "link not allowed")
    assert(build(sc(text = "[x](https://vectorbase.org/) and [y]({ncbi})")).isRight)
  }

  test("{exon} on a target that has no exon number") {
    assertError(build(sc(text = "exon {exon}", target = Target.Gene)), "does not apply to this target")
    assert(build(sc(text = "exon {exon}", target = Target.Exon(1))).isRight)
  }

  test("an invalid body is reported") {
    assertError(build(sc(text = "")), "invalid body")
  }

  test("a target that exists nowhere skips the scenario") {
    val result = build(sc(target = Target.Exon(50))).toOption.get
    assertEquals(result.threads, Nil)
    assertEquals(result.skipped.map(_._1), List("s"))
  }

  test("times that tie or are out of order") {
    assertError(build(sc(steps = List(r("r1", p2, 1.hour)))), "steps are not in time order at")
    assertError(build(sc(steps = List(r("r1", p2, 3.hours), r("r2", p2, 2.hours)))), "steps are not in time order at")
    // an edit at the same time as another event is a tie
    assertError(
      build(sc(steps = List(r("r1", p2, 3.hours)), edits = List(3.hours -> "tie"))),
      "times do not increase"
    )
  }

  test("times outside the script's span") {
    assertError(build(sc(at = DemoScript.Span)), "outside the span")
    assertError(build(sc(steps = List(r("r1", p2, 29.days)))), "outside the span")
    assertError(build(sc(at = -1.hour)), "outside the span")
  }

  test("an edit or delete of a comment that is already deleted") {
    val deleted = List(Step.DeleteComment(CommentRef.Opener, 2.hours))
    assertError(
      build(sc(steps = deleted, edits = List(3.hours -> "late edit"))),
      "edit of a comment that is not visible"
    )
    assertError(
      build(sc(steps = deleted ++ List(Step.DeleteComment(CommentRef.Opener, 3.hours)))),
      "delete of a comment that is not visible"
    )
  }

  test("a hidden comment cannot be hidden or edited again") {
    val hide = List(Step.Hide(CommentRef.Opener, 2.hours))
    assertError(build(sc(steps = hide ++ List(Step.Hide(CommentRef.Opener, 3.hours)))), "hide of a comment")
    assertError(build(sc(steps = hide, edits = List(3.hours -> "x"))), "edit of a comment that is not visible")
  }

  test("a delete of an unknown reply") {
    assertError(build(sc(steps = List(Step.DeleteComment(CommentRef.ReplyRef("zz"), 2.hours)))), "unknown comment")
  }

  test("events after the person deleted their account") {
    val gone = Step.DeleteAccount(p2, 3.hours)
    assertError(build(sc(steps = List(gone, r("r1", p2, 4.hours)))), "p2 acts after deleting their account")
    assertError(
      build(sc(steps = List(r("r1", p2, 2.hours), gone, Step.DeleteComment(CommentRef.ReplyRef("r1"), 4.hours)))),
      "p2 acts after deleting their account"
    )
    val edited = Step.Reply("r1", Post(p2, 2.hours, "x", List(4.hours -> "late edit")))
    assertError(build(sc(steps = List(edited, gone))), "p2 acts after deleting their account")
    assert(build(sc(steps = List(r("r1", p2, 2.hours), gone))).isRight)
  }

  test("a person acting in a later scenario after deleting their account in an earlier one") {
    val gone = sc("a", steps = List(r("r1", p2, 2.hours), Step.DeleteAccount(p2, 3.hours)))
    assertError(build(gone, sc("b", by = p2)), "p2 opens a thread after deleting their account")
    assertError(build(gone, sc("b", steps = List(r("r1", p2, 2.hours)))), "p2 acts after deleting their account")
    assert(build(gone, sc("b", steps = List(r("r1", p1, 2.hours)))).isRight)
  }

  test("a second DeleteAccount, and one of an unknown person") {
    val first = Step.DeleteAccount(p2, 3.hours)
    assertError(
      build(sc(steps = List(r("r1", p2, 2.hours), first, Step.DeleteAccount(p2, 4.hours)))),
      "deletes their account twice"
    )
    assertError(build(sc(steps = List(Step.DeleteAccount(PersonKey("ghost"), 3.hours)))), "unknown person ghost")
  }

  test("a reply to a thread with no visible comment left") {
    val del = Step.DeleteComment(CommentRef.Opener, 2.hours)
    assertError(build(sc(steps = List(del, r("r1", p2, 3.hours)))), "reply r1 to a thread with no visible comment")
    assertError(
      build(sc(steps = List(Step.Hide(CommentRef.Opener, 2.hours), r("r1", p2, 3.hours)))),
      "no visible comment"
    )
    assert(
      build(
        sc(steps = List(r("r1", p2, 2.hours), Step.DeleteComment(CommentRef.Opener, 3.hours), r("r2", p2, 4.hours)))
      ).isRight
    )
  }

  test("keys outside [a-z0-9-]+") {
    List("x/y", "Up", "a b", "a_b", "").foreach { k =>
      assertError(build(sc(k)), "must match [a-z0-9-]+")
      assertError(build(sc(steps = List(r(k, p2, 2.hours)))), "must match [a-z0-9-]+")
    }
    assert(build(sc("a-1", steps = List(r("r-2", p2, 2.hours)))).isRight)
  }

  test("duplicate reply keys") {
    assertError(build(sc(steps = List(r("r1", p2, 2.hours), r("r1", p2, 3.hours)))), "duplicate reply key r1")
  }

  test("sameGeneAs must name an earlier scenario") {
    val same = GeneQuery(None, 0, Nil, Some("later"))
    assertError(build(sc("a", query = same), sc("later")), "sameGeneAs later is not an earlier scenario")
    assertError(
      build(sc("a", query = GeneQuery(None, 0, Nil, Some("nope")))),
      "sameGeneAs nope is not an earlier scenario"
    )
    assertError(build(sc("a", query = GeneQuery(None, 0, Nil, Some("a")))), "sameGeneAs a is not an earlier scenario")
    assert(build(sc("first"), sc("a", query = GeneQuery(None, 0, Nil, Some("first")))).isRight)
  }

  test("edit times must ascend and come after the post") {
    assertError(build(sc(edits = List(3.hours -> "a", 2.hours -> "b"))), "edit times are not ascending")
    assertError(build(sc(edits = List(3.hours -> "a", 3.hours -> "b"))), "edit times are not ascending")
    assertError(build(sc(edits = List(1.hour -> "same as the post"))), "edit times are not ascending")
    assertError(build(sc(edits = List(30.minutes -> "before the post"))), "edit times are not ascending")
    assert(build(sc(edits = List(2.hours -> "a", 3.hours -> "b"))).isRight)
  }

  test("links: autolinks, bare URLs, reference definitions, raw HTML and other inline links are rejected") {
    List(
      "<https://evil.example/x>",
      "see https://evil.example/x for more",
      "[ref]: https://evil.example/x",
      "<a href=\"https://evil.example/x\">x</a>",
      "[x](https://evil.example/x)",
      "[x](https://vectorbase.org/evil)",
      "[x](https://www.ncbi.nlm.nih.gov/pubmed/1)",
      "ftp://evil.example/x"
    ).foreach(t => assertError(build(sc(text = t)), "link not allowed"))
  }

  test("links: VectorBase and NCBI gene links pass") {
    assert(build(sc(text = "[v](https://vectorbase.org/)")).isRight)
    assert(build(sc(text = "[g]({ncbi}) and [g2](https://www.ncbi.nlm.nih.gov/gene/123)")).isRight)
    assert(build(sc(text = "<https://vectorbase.org/>")).isRight)
    assert(build(sc(text = "no links, only a port 8080 and a colon: here")).isRight)
  }

  test("the real script still builds on tiny with 8 threads and 30 comments") {
    val p = DemoPlan.build(tiny, tinyIndex, DemoScript.scenarios, DemoScript.people).toOption.get
    assertEquals(p.threads.size, 8)
    assertEquals(p.threads.size + p.threads.flatMap(_.events).count(_.isInstanceOf[PlannedEvent.Reply]), 30)
    assertEquals(p.skipped, Nil)
  }

  test("the departed opener is hedged") {
    val body = thread("departed").request.body.value
    assert(body.contains("might list more than one"), body)
    assert(!body.contains("lists more than one"))
  }

  test("duplicate scenario keys") {
    assertError(build(sc("a"), sc("a")), "duplicate scenario key a")
  }

  test("unknown person") {
    assertError(build(sc(by = PersonKey("ghost"))), "unknown person ghost")
    assertError(build(sc(steps = List(r("r1", PersonKey("ghost2"), 2.hours)))), "unknown person ghost2")
  }

  test("more than 10 new comments by one person") {
    val replies = (1 to 10).toList.map(i => r(s"r$i", p1, (i + 1).hours))
    assertError(build(sc(steps = replies)), "p1 writes 11 new comments")
    assert(build(sc(steps = replies.take(9))).isRight)
  }

  test("a transcript target on a top-level mRNA is skipped, not planned as a claim the server would reject") {
    // a top-level mRNA with exons has no gene, so the resolver would reject a transcript claim; the picker skips it
    val lines = List(
      "##gff-version 3",
      "SEQ1\tt\tmRNA\t101\t400\t.\t+\t.\tID=rna-T1;Name=T1",
      "SEQ1\tt\texon\t101\t200\t.\t+\t.\tID=e1;Parent=rna-T1",
      "SEQ1\tt\texon\t301\t400\t.\t+\t.\tID=e2;Parent=rna-T1"
    )
    val index = genomebrowser.domain.annotation.AnnotationIndex.build(lines).toOption.get
    val result =
      DemoPlan.build(assemblyWith(1000), index, List(sc(target = Target.Transcript)), people)
    result.fold(
      es => fail(s"expected a plan, got $es"),
      plan => {
        assertEquals(plan.threads, Nil)
        assertEquals(plan.skipped.map(_._1), List("s"))
      }
    )
  }

  test("all errors are reported together") {
    val result = build(sc("a", text = "{x}"), sc("b", text = "{y}"))
    result.fold(es => assert(es.size >= 2, es.toString), _ => fail("expected errors"))
  }

  test("a top-level mRNA with an exon or intron target plans (those claims resolve) and is labelled by its own name") {
    val lines = List(
      "##gff-version 3",
      "SEQ1	t	mRNA	101	400	.	+	.	ID=rna-T1;Name=T1",
      "SEQ1	t	exon	101	200	.	+	.	ID=e1;Parent=rna-T1",
      "SEQ1	t	exon	301	400	.	+	.	ID=e2;Parent=rna-T1"
    )
    val index = genomebrowser.domain.annotation.AnnotationIndex.build(lines).toOption.get
    List[Target](Target.Exon(1), Target.Intron(1)).foreach { t =>
      val plan = DemoPlan.build(assemblyWith(1000), index, List(sc(target = t)), people).toOption.get
      assertEquals(plan.threads.size, 1)
      assert(plan.threads.head.featureLabel.exists(_.contains("gene T1")), plan.threads.head.featureLabel.toString)
    }
  }
}
