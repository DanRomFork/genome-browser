package genomebrowser.cli.demo

import genomebrowser.domain.annotation.Strand

import scala.concurrent.duration.*

/** The demo content. Times are offsets from the seeding base (28 days before now). Bodies may use the placeholders
  * `{gene}`, `{product}`, `{transcript}`, `{exons}`, `{exon}`, `{seq}`, `{locus}` and `{ncbi}`; see `DemoPlan`.
  * Everything is hedged on purpose: the genes are picked by rule, so no body may claim anything specific.
  */
object DemoScript {

  val Span: FiniteDuration = 28.days

  private val kenji = PersonKey("kenji")
  private val aiko = PersonKey("aiko")
  private val maria = PersonKey("maria")
  private val lars = PersonKey("lars")
  private val priya = PersonKey("priya")
  private val dana = PersonKey("dana")

  val people: List[DemoPerson] = List(
    DemoPerson(kenji, "Kenji Watanabe"),
    DemoPerson(aiko, "Aiko Tanaka"),
    DemoPerson(maria, "Maria Santos"),
    DemoPerson(lars, "Lars Nyberg"),
    DemoPerson(priya, "Priya Raman"),
    DemoPerson(dana, "Dana Whitfield")
  )

  private def at(days: Int, hours: Int, minutes: Int = 0): FiniteDuration =
    days.days + hours.hours + minutes.minutes

  private def md(lines: String*): String = lines.mkString("\n")

  private def reply(key: String, by: PersonKey, when: FiniteDuration, text: String): Step =
    Step.Reply(key, Post(by, when, text))

  val scenarios: List[Scenario] = List(
    Scenario(
      key = "gene-model",
      title = "3′ end of {gene} looks different in our RNA-seq",
      query = GeneQuery(
        Some(Strand.Plus),
        3,
        List("acetylcholinesterase", "cytochrome P450 6", "glutathione S-transferase"),
        None
      ),
      target = Target.Gene,
      opener = Post(
        kenji,
        at(2, 9),
        md(
          "The current model for **{product}** (`{gene}`) has {exons} exons, but our larval RNA-seq",
          "supports a different 3′ end. Has anyone else looked at this?",
          "",
          "- reads pile up about 400 bp past the annotated end",
          "- no reads across the last annotated intron",
          "",
          "NCBI record: [{gene}]({ncbi})"
        )
      ),
      steps = List(
        Step.Reply(
          "r1",
          Post(
            aiko,
            at(2, 11),
            "We see something similar in our adult female libraries, though I would not call it conclusive yet.",
            List(
              at(2, 12, 30) -> md(
                "We see something similar in our adult female libraries, though I would not call it conclusive yet.",
                "Coverage drops off sharply about 300 bp past the annotated end."
              ),
              at(3, 8) -> md(
                "We see something similar in our adult female libraries, though I would not call it conclusive yet.",
                "Coverage drops off sharply about 300 bp past the annotated end.",
                "",
                "Could be a longer 3′ UTR rather than an extra exon. I will check the stranded reads."
              )
            )
          )
        ),
        reply(
          "r2",
          maria,
          at(2, 15),
          md(
            "Is the `{transcript}` model the same in [VectorBase](https://vectorbase.org/)? Their browser may",
            "be useful for a quick comparison.",
            "",
            "Annotation can lag behind new RNA-seq, so a disagreement like this is not unusual."
          )
        ),
        reply(
          "r3",
          lars,
          at(3, 10),
          md(
            "In our hands a 3′ RACE on {gene} gave a product slightly larger than expected, but only in",
            "2 of 5 pools. I would hold off on any claim until we repeat it."
          )
        )
      )
    ),
    Scenario(
      key = "exon-minus",
      title = "Counting exons on the minus strand ({gene})",
      query = GeneQuery(
        Some(Strand.Minus),
        3,
        List("cytochrome P450 6", "glutathione S-transferase", "acetylcholinesterase"),
        None
      ),
      target = Target.Exon(1),
      opener = Post(
        maria,
        at(5, 10),
        md(
          "Quick sanity check on numbering: `{gene}` is on the minus strand, so exon {exon} of",
          "`{transcript}` is the *rightmost* one, at {locus}."
        ),
        List(
          at(5, 11) -> md(
            "Quick sanity check on numbering: `{gene}` is on the minus strand, so exon {exon} of",
            "`{transcript}` is the *rightmost* one, at {locus}.",
            "",
            "We design primers from the 5′ end, so I want to make sure we all count the same way."
          )
        )
      ),
      steps = List(
        reply(
          "r1",
          kenji,
          at(5, 14),
          md(
            "Agreed. Exon 1 is the 5′-most exon, which on the minus strand has the highest coordinates.",
            "In the browser it sits at the right-hand end of the gene."
          )
        ),
        reply(
          "r2",
          priya,
          at(6, 9),
          md(
            "Worth remembering when we compare with older notes: if their numbering ran left to right,",
            "our exon 1 would be their last exon.",
            "",
            "> exon 1 = 5′-most exon, whatever the strand"
          )
        )
      )
    ),
    Scenario(
      key = "intron-junction",
      title = "First intron of {gene}",
      query = GeneQuery(None, 0, Nil, Some("exon-minus")),
      target = Target.Intron(1),
      opener = Post(
        lars,
        at(7, 13),
        md(
          "Looking at the junction after exon {exon} of `{transcript}` ({locus}). Our spliced reads put the",
          "donor site within a few bases of the annotated one, but I would not rule out an alternative",
          "acceptor.",
          "",
          "This range sits directly next to the exon thread above: the two touch without overlapping."
        )
      ),
      steps = List(
        reply(
          "r1",
          maria,
          at(7, 16),
          md(
            "We saw only a handful of reads across that junction in our field-caught pools. It could be",
            "low expression rather than anything about the splice site."
          )
        ),
        reply(
          "r2",
          lars,
          at(8, 9),
          "Fair point. I will look at the larval libraries too, where this gene seems to be expressed more strongly."
        )
      )
    ),
    Scenario(
      key = "primer-table",
      title = "Primers for exon {exon} of {transcript}",
      query = GeneQuery(Some(Strand.Plus), 2, List("glutathione S-transferase", "cytochrome P450"), None),
      target = Target.Exon(2),
      opener = Post(
        priya,
        at(10, 9, 30),
        md(
          "Primers we use for exon {exon} of {transcript}:",
          "",
          "| name | sequence (5′→3′) | Tm |",
          "|---|---|---|",
          "| ex{exon}-F | `ACGTTGCAGGTCAAGCTGTT` | 60 °C |",
          "| ex{exon}-R | `TTGACCAGCTTGACGTTGCA` | 60 °C |",
          "",
          "> Amplicon spans the {locus} region; works on field-caught pools."
        ),
        List(
          at(10, 10, 15) -> md(
            "Primers we use for exon {exon} of {transcript}:",
            "",
            "| name | sequence (5′→3′) | Tm |",
            "|---|---|---|",
            "| ex{exon}-F | `ACGTTGCAGGTCAAGCTGTT` | 60 °C |",
            "| ex{exon}-R | `TTGACCAGCTTGACGTTGCA` | 60 °C |",
            "",
            "> Amplicon spans the {locus} region; works on field-caught pools.",
            "",
            "Not validated on every strain, so please check before ordering."
          )
        )
      ),
      steps = List(
        reply(
          "r1",
          aiko,
          at(10, 15),
          md(
            "Thanks! We used the same forward primer on a different strain and got a clean band.",
            "Annealing at 58 °C worked better for us than 60 °C, but that may just be our polymerase."
          )
        ),
        reply(
          "r2",
          priya,
          at(11, 8),
          md(
            "Good to know, I will try a gradient. The program we run for now:",
            "",
            "```",
            "95 °C  3 min",
            "35 x (95 °C 30 s, 58 °C 30 s, 72 °C 45 s)",
            "72 °C  5 min",
            "```"
          )
        )
      )
    ),
    Scenario(
      key = "snp",
      title = "Possible variant at {locus}",
      query = GeneQuery(None, 0, Nil, Some("primer-table")),
      target = Target.Base(2),
      opener = Post(
        aiko,
        at(12, 10),
        md(
          "There is a single base at {locus}, inside exon {exon} of `{gene}`, that differs between our two",
          "lab colonies. Probably a polymorphism rather than a sequencing error, but we have only one run so far."
        )
      ),
      steps = List(
        reply(
          "r1",
          lars,
          at(12, 12),
          "Sample IDs for the calls: CX-0412, CX-0418, CX-0431, CX-0440. The plate map is on the shared drive."
        ),
        reply(
          "r2",
          maria,
          at(12, 16),
          md(
            "Could you also check which strain each sample came from? Several of our colonies were mixed a few",
            "generations back, so I would want a second sample before reading much into it."
          )
        ),
        Step.Hide(CommentRef.ReplyRef("r1"), at(12, 20)),
        reply("r3", aiko, at(13, 9), "Will do. I will resequence with a different primer pair and report back.")
      )
    ),
    Scenario(
      key = "promoter",
      title = "Region upstream of {gene}",
      query = GeneQuery(None, 0, Nil, Some("gene-model")),
      target = Target.Upstream(100, 300),
      opener = Post(
        priya,
        at(15, 9),
        md(
          "Looking at the region upstream of `{gene}` ({locus}). Does anyone have ChIP or ATAC data for it?",
          "I have a few ideas for a reporter construct but nothing solid."
        )
      ),
      steps = List(
        reply(
          "r1",
          kenji,
          at(15, 11),
          md(
            "We have ATAC from larval heads, but coverage over this region is thin, so I would treat any peak",
            "there as tentative.",
            "",
            "- the region looks AT-rich",
            "- no obvious conservation in the few species we compared"
          )
        ),
        reply(
          "r2",
          aiko,
          at(15, 14),
          "Our reporter assays use a similar region size. About 300 bp is often enough to see something, though not always."
        ),
        Step.DeleteComment(CommentRef.Opener, at(16, 10))
      )
    ),
    Scenario(
      key = "departed",
      title = "Which transcript of {gene} to cite?",
      query = GeneQuery(None, 2, Nil, None),
      target = Target.Transcript,
      opener = Post(
        dana,
        at(18, 10),
        md(
          "Does anyone know if `{transcript}` is the transcript people usually quote for {product}? The record",
          "might list more than one and I want to cite the right one in our methods.",
          "",
          "[{gene} on NCBI]({ncbi})"
        )
      ),
      steps = List(
        reply(
          "r1",
          kenji,
          at(18, 13),
          md(
            "I usually go with the longest transcript, but our group has not settled on a convention.",
            "It might be worth raising at the next lab meeting."
          )
        ),
        reply(
          "r2",
          dana,
          at(19, 9),
          "Thanks, I will bring it up. Meanwhile I will use `{transcript}` and note the choice in the methods."
        ),
        Step.DeleteAccount(dana, at(19, 12))
      )
    ),
    Scenario(
      key = "long-thread",
      title = "Running notes on {gene}",
      query = GeneQuery(None, 2, List("glutathione S-transferase", "cytochrome P450"), None),
      target = Target.Gene,
      opener = Post(
        lars,
        at(6, 9),
        md(
          "Starting a running thread for notes on **{product}** (`{gene}`, {locus}). Please add observations",
          "here instead of opening new threads.",
          "",
          "1. expression in larvae versus adults",
          "2. differences between colonies",
          "3. anything odd in the gene model ({exons} exons in `{transcript}`)"
        )
      ),
      steps = List(
        reply(
          "r1",
          kenji,
          at(8, 14),
          "First note: in our larval pools the gene looks expressed at moderate levels. No adult data yet."
        ),
        reply(
          "r2",
          aiko,
          at(12, 10),
          "Adult males look similar to larvae in our hands, with the caveat that we only have 2 replicates."
        ),
        Step.DeleteComment(CommentRef.ReplyRef("r2"), at(13, 9)),
        reply(
          "r3",
          priya,
          at(17, 15),
          md(
            "Added 3 more replicates. The adult signal is lower than I first thought, roughly half of larval",
            "levels *if* the normalisation is right. I will redo it with a second reference gene."
          )
        ),
        reply(
          "r4",
          lars,
          at(21, 9),
          md(
            "Summary so far:",
            "",
            "- larvae: moderate",
            "- adults: lower, still uncertain",
            "- colonies: no clear difference yet",
            "",
            "> Nothing here is final; all numbers come from small pools."
          )
        ),
        reply(
          "r5",
          maria,
          at(24, 11),
          md(
            "For comparison, [VectorBase](https://vectorbase.org/) has public expression data for other",
            "mosquitoes. Orthologs might be informative, but I have not checked that yet."
          )
        ),
        reply(
          "r6",
          kenji,
          at(26, 22),
          "Thanks all. I will collect the replicates in one table next week and post the summary here."
        )
      )
    )
  )
}
