package genomebrowser.domain.comments

import munit.FunSuite

class MarkdownTextSuite extends FunSuite {
  private val Ws = "[\\p{javaWhitespace}]+".r
  private def collapse(s: String): String = Ws.replaceAllIn(s, " ").strip()

  private val cases: List[(String, String)] = List(
    "**bold** and *em* and _em_ and __strong__" -> "bold and em and em and strong",
    "snake_case_name and LOC_123_abc stay" -> "snake_case_name and LOC_123_abc stay",
    "2 * 3 * 4 = 24" -> "2 * 3 * 4 = 24",
    "a*b*c" -> "abc",
    "* not a list*" -> "not a list*",
    "***both***" -> "both",
    "~~struck~~ and ~one~ and ~~~three~~~" -> "struck and one and ~~~three~~~",
    "`code *x*` and ``a ` b``" -> "code *x* and a ` b",
    "unclosed `tick" -> "unclosed `tick",
    "```scala\nval x = *1*\n```\nafter" -> "val x = *1* after",
    "~~~\nunclosed fence *x*" -> "unclosed fence *x*",
    "[link text](https://x.org \"title\") here" -> "link text here",
    "[a](<dest with space>) [b](u(1)(2))" -> "a b",
    "![alt *text*](img.png)" -> "alt text",
    "[![badge](b.svg)](https://ci)" -> "badge",
    "[ref][r] and [r] and [missing] and [sic]\n\n[r]: https://x.org" -> "ref and r and [missing] and [sic]",
    "[^1] footnote\n\n[^1]: note" -> "^1 footnote", // design §2.3: footnotes not modelled, [^1] is a reference link with text ^1
    "# Heading #\n## Two\nText" -> "Heading Two Text",
    "#hashtag stays" -> "#hashtag stays",
    "Setext\n======\nbody" -> "Setext body",
    "- item one\n- item two\n  * nested\n+ plus" -> "item one item two nested plus",
    "1. first\n2. second" -> "1. first 2. second",
    "2023. A year" -> "2023. A year",
    "- [ ] todo\n- [x] done" -> "todo done",
    "> quoted\n> > nested **b**" -> "quoted nested b",
    "| Gene | Length |\n|:-----|-------:|\n| LOC1 | 500 |\n| `a\\|b` | 3 |" -> "Gene Length LOC1 500 a|b 3",
    "a | b\nnot a table" -> "a | b not a table",
    "---\n***\n___" -> "",
    "para\n---" -> "para",
    "<b>raw</b> & <!-- c --> <br>" -> "<b>raw</b> & <!-- c --> <br>",
    "<https://example.org/a_b> <me@example.org>" -> "https://example.org/a_b me@example.org",
    "\\*not em\\* and \\_x\\_ and \\\\" -> "*not em* and _x_ and \\",
    "&amp; &lt;tag&gt; &#35; &#x1F9EC; &bogus; &#0;" -> "& <tag> # \uD83E\uDDEC &bogus; \uFFFD", // design §2.3: invalid numeric entity is U+FFFD
    "line one  \nline two\\\nthree" -> "line one line two three",
    "    indented code *x*" -> "indented code *x*",
    "**unclosed bold" -> "**unclosed bold",
    "_a_b_" -> "a_b",
    "*a **b** c*" -> "a b c",
    "http://example.org/x_y_z" -> "http://example.org/x_y_z",
    "[text](javascript:alert(1))" -> "text",
    "Is exon 3 of *LOC123* real? See [paper](https://doi.org/10.1/x)." -> "Is exon 3 of LOC123 real? See paper.",
    "![](x.png)" -> ""
  )

  test("the table has 42 cases") { assertEquals(cases.size, 42) }

  cases.zipWithIndex.foreach { case ((in, expected), i) =>
    test(s"case ${i + 1}: ${in.replace("\n", "\\n").take(60)}") {
      assertEquals(collapse(MarkdownText.plain(in)), expected)
    }
  }

  test("ordered list keeps the start number and counts up") {
    assertEquals(collapse(MarkdownText.plain("3. a\n4. b\n5. c")), "3. a 4. b 5. c")
  }

  test("ordered list nested in a bullet") {
    assertEquals(collapse(MarkdownText.plain("- x\n  1. one\n  2. two")), "x 1. one 2. two")
  }

  test("empty input gives empty output") { assertEquals(MarkdownText.plain(""), "") }

  test("blocks are separated by newlines") {
    assertEquals(MarkdownText.plain("a\n\nb").trim, "a\nb")
  }

  test("table rows are separated by newlines, cells by a space") {
    val out = MarkdownText.plain("| a | b |\n|---|---|\n| c | d |").trim.linesIterator.map(_.trim).toList
    assertEquals(out, List("a b", "c d"))
  }
}
