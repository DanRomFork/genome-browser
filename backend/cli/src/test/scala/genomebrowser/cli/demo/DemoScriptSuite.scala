package genomebrowser.cli.demo

import scala.concurrent.duration.*

class DemoScriptSuite extends munit.FunSuite {

  private val scenarios = DemoScript.scenarios
  private val Known = Set("gene", "product", "transcript", "exons", "exon", "seq", "locus", "ncbi")

  private def posts(s: Scenario): List[Post] = s.opener :: s.steps.collect { case Step.Reply(_, p) => p }

  private def texts(s: Scenario): List[String] =
    s.title :: posts(s).flatMap(p => p.text :: p.edits.map(_._2))

  private def allBodies: List[String] = scenarios.flatMap(s => posts(s).flatMap(p => p.text :: p.edits.map(_._2)))

  test("the script has 6 people and 8 scenarios with distinct keys") {
    assertEquals(DemoScript.people.size, 6)
    assertEquals(DemoScript.people.map(_.key).distinct.size, 6)
    assertEquals(scenarios.size, 8)
    assertEquals(scenarios.map(_.key).distinct.size, 8)
    assertEquals(DemoScript.Span, 28.days)
  }

  test("demo people have demo.test emails") {
    assertEquals(DemoScript.people.map(_.email).toSet.size, 6)
    assert(DemoScript.people.forall(_.email.endsWith("@demo.test")))
  }

  test("every placeholder in titles and bodies is a known one") {
    val found = scenarios.flatMap(texts).flatMap("""\{([A-Za-z_]+)\}""".r.findAllMatchIn(_).map(_.group(1)))
    assert(found.nonEmpty)
    assertEquals(found.toSet.diff(Known), Set.empty[String])
  }

  test("only VectorBase and NCBI gene links appear") {
    val links = allBodies.flatMap("""\]\(([^)]*)\)""".r.findAllMatchIn(_).map(_.group(1)))
    assert(links.nonEmpty)
    links.foreach(l => assert(l == "https://vectorbase.org/" || l == "{ncbi}", l))
    assert(!allBodies.exists(_.contains("http://")))
  }

  test("Markdown features all appear somewhere") {
    val b = allBodies
    assert(b.exists(_.contains("**")), "bold")
    assert(b.exists(_.matches("(?s).*(^|\\n)- .*")), "bullet list")
    assert(b.exists(_.matches("(?s).*(^|\\n)1\\. .*")), "ordered list")
    assert(b.exists(_.contains("`")), "inline code")
    assert(b.exists(_.contains("```")), "code block")
    assert(b.exists(_.matches("(?s).*(^|\\n)> .*")), "blockquote")
    assert(b.exists(_.contains("|---|")), "table")
    assert(b.exists(_.matches("(?s).*\\*[^*\\s][^*]*\\*.*")), "emphasis")
    assert(b.exists(_.contains("](")), "link")
  }

  test("no prose paragraph is hard-wrapped: two prose lines never follow each other directly") {
    // Every newline renders as a line break, so a wrapped paragraph would show broken lines.
    def structural(l: String): Boolean =
      l.matches("""^\s*([-*+]|\d+\.)\s.*""") || l.startsWith(">") || l.startsWith("|") || l.startsWith("```")
    // Drop fenced code (``` toggles), then look at each remaining pair of adjacent lines.
    def outsideFences(lines: List[String]): List[String] =
      lines
        .foldLeft((false, List.empty[String])) { case ((inFence, kept), line) =>
          if (line.startsWith("```")) (!inFence, "" :: kept)
          else if (inFence) (inFence, kept)
          else (inFence, line :: kept)
        }
        ._2
        .reverse
    def prose(l: String): Boolean = l.trim.nonEmpty && !structural(l)
    allBodies.foreach { body =>
      outsideFences(body.split("\n", -1).toList).sliding(2).foreach {
        case List(a, b) => assert(!(prose(a) && prose(b)), s"hard-wrapped lines in: $body")
        case _          => ()
      }
    }
  }

  test("every author is a known person and nobody writes more than 10 new comments") {
    val known = DemoScript.people.map(_.key).toSet
    val authors = scenarios.flatMap(posts).map(_.by)
    assertEquals(authors.toSet.diff(known), Set.empty[PersonKey])
    authors.groupBy(identity).foreach { case (k, v) => assert(v.size <= 10, s"${k.value} writes ${v.size}") }
  }

  test("every person has something to say") {
    val authors = scenarios.flatMap(posts).map(_.by).toSet
    assertEquals(authors, DemoScript.people.map(_.key).toSet)
  }

  test("times are distinct, ordered inside a scenario and within [0, 28 days)") {
    scenarios.foreach { s =>
      val stepTimes = s.opener.at :: s.steps.map(_.at)
      assertEquals(stepTimes, stepTimes.sorted, s.key)
      assertEquals(stepTimes.distinct, stepTimes, s.key)
      val editTimes = posts(s).flatMap(p => p.edits.map(_._1))
      val all = stepTimes ++ editTimes
      assertEquals(all.distinct.size, all.size, s"${s.key}: duplicate times")
      all.foreach(t => assert(t >= Duration.Zero && t < DemoScript.Span, s"${s.key}: $t"))
      posts(s).foreach { p =>
        val e = p.edits.map(_._1)
        assertEquals(e, e.sorted)
        e.foreach(t => assert(t > p.at, s"${s.key}: edit before post"))
      }
    }
  }

  test("deletes and hides refer to comments in the same scenario") {
    scenarios.foreach { s =>
      val replyKeys = s.steps.collect { case Step.Reply(k, _) => k }.toSet
      assertEquals(replyKeys.size, s.steps.count(_.isInstanceOf[Step.Reply]), s"${s.key}: duplicate reply keys")
      s.steps.foreach {
        case Step.DeleteComment(CommentRef.ReplyRef(k), _) => assert(replyKeys(k), s"${s.key}: $k")
        case Step.Hide(CommentRef.ReplyRef(k), _)          => assert(replyKeys(k), s"${s.key}: $k")
        case _                                             => ()
      }
    }
  }

  test("nobody writes anything after deleting their account") {
    val deletions = for {
      s <- scenarios
      Step.DeleteAccount(p, t) <- s.steps
    } yield (p, t)
    assert(deletions.nonEmpty)
    deletions.foreach { case (person, deletedAt) =>
      val later = for {
        s <- scenarios
        post <- posts(s)
        if post.by == person
        t <- post.at :: post.edits.map(_._1)
        if t > deletedAt
      } yield (s.key, t)
      assertEquals(later, Nil, person.value)
    }
  }

  test("the script covers the scenarios it promises") {
    val byKey = scenarios.map(s => s.key -> s).toMap
    assert(byKey("snp").steps.exists(_.isInstanceOf[Step.Hide]))
    assert(byKey("promoter").steps.contains(Step.DeleteComment(CommentRef.Opener, 16.days + 10.hours)))
    assert(byKey("departed").steps.exists(_.isInstanceOf[Step.DeleteAccount]))
    assert(posts(byKey("gene-model")).exists(_.edits.size >= 2), "a comment edited more than once")
    assertEquals(byKey("long-thread").steps.count(_.isInstanceOf[Step.Reply]), 6)
  }

  test("scenarios using sameGeneAs name earlier scenarios") {
    scenarios.zipWithIndex.foreach { case (s, i) =>
      s.query.sameGeneAs.foreach(k => assert(scenarios.take(i).exists(_.key == k), s.key))
    }
  }
}
