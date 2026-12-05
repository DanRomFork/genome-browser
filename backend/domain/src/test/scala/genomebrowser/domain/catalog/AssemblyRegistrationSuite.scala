package genomebrowser.domain.catalog

import munit.ScalaCheckSuite
import org.scalacheck.Gen
import org.scalacheck.Prop.forAll

class AssemblyRegistrationSuite extends ScalaCheckSuite {

  private def ok[A](e: Either[CatalogError, A]): A = e.fold(err => fail(err.message), identity)
  private def sn(s: String): SequenceName = ok(SequenceName.from(s))
  private def seq(name: String, length: Long, aliases: String*): RefSequence =
    RefSequence(sn(name), length, aliases.toList.map(sn))

  private val accession = ok(Accession.from("GCF_000000001.1"))
  private val organism = Organism("Spikeus testensis", ok(TaxonId.from(900000)))
  private val set = NewAnnotationSet(ok(AnnotationSetId.from("ncbi-refseq-test1")), "NCBI RefSeq", "TEST1")

  private def from(
      sequences: List[RefSequence],
      name: String = "spike",
      source: String = "NCBI RefSeq",
      org: Organism = organism,
      annotationSet: NewAnnotationSet = set
  ) = AssemblyRegistration.from(accession, name, source, org, sequences, annotationSet)

  private val good = List(seq("A", 10, "a1", "a2"), seq("B", 20))

  test("accepts a valid registration and keeps the data and order") {
    val r = from(good).fold(es => fail(es.toString), identity)
    assertEquals(r.sequences, good)
    assertEquals(r.accession, accession)
    assertEquals(r.annotationSet, set)
  }

  test("rejects no sequences") {
    assertEquals(from(Nil), Left(List(CatalogError.NoSequences)))
  }

  test("rejects zero and negative lengths") {
    val a = seq("A", 0)
    val b = seq("B", -3)
    assertEquals(
      from(List(a, b, seq("C", 1))),
      Left(List(CatalogError.NonPositiveLength(a.name, 0), CatalogError.NonPositiveLength(b.name, -3)))
    )
  }

  test("accepts length 1") {
    assert(from(List(seq("A", 1))).isRight)
  }

  test("rejects a duplicate sequence name") {
    assertEquals(from(List(seq("A", 1), seq("A", 2))), Left(List(CatalogError.DuplicateName(sn("A")))))
  }

  test("rejects an alias equal to the sequence's own name") {
    assertEquals(from(List(seq("A", 1, "A"))), Left(List(CatalogError.DuplicateName(sn("A")))))
  }

  test("rejects an alias equal to another sequence's name") {
    assertEquals(from(List(seq("A", 1, "B"), seq("B", 2))), Left(List(CatalogError.DuplicateName(sn("B")))))
  }

  test("rejects an alias repeated across sequences") {
    assertEquals(from(List(seq("A", 1, "x"), seq("B", 2, "x"))), Left(List(CatalogError.DuplicateName(sn("x")))))
  }

  test("rejects an alias repeated within one sequence") {
    assertEquals(from(List(seq("A", 1, "x", "x"))), Left(List(CatalogError.DuplicateName(sn("x")))))
  }

  test("text fields: empty rejected, at the limit accepted, over the limit rejected") {
    assert(from(good, name = "n" * 200, source = "s" * 100).isRight)
    assert(from(good, annotationSet = set.copy(release = "r" * 100)).isRight)
    assert(from(good, org = organism.copy(scientificName = "o" * 200)).isRight)

    assertEquals(from(good, name = "n" * 201), Left(List(CatalogError.InvalidText("assembly name", 200))))
    assertEquals(from(good, name = ""), Left(List(CatalogError.InvalidText("assembly name", 200))))
    assertEquals(from(good, source = "s" * 101), Left(List(CatalogError.InvalidText("assembly source", 100))))
    assertEquals(
      from(good, org = organism.copy(scientificName = "o" * 201)),
      Left(List(CatalogError.InvalidText("organism scientific name", 200)))
    )
    assertEquals(
      from(good, annotationSet = set.copy(source = "")),
      Left(List(CatalogError.InvalidText("annotation set source", 100)))
    )
    assertEquals(
      from(good, annotationSet = set.copy(release = "r" * 101)),
      Left(List(CatalogError.InvalidText("annotation set release", 100)))
    )
  }

  test("text length counts code points, not UTF-16 units") {
    val emoji = "🧬" // one code point, two chars
    assert(from(good, name = emoji * 200).isRight)
    assert(from(good, name = emoji * 201).isLeft)
  }

  test("errors accumulate") {
    val a = seq("A", 0, "dup")
    val b = seq("B", 5, "dup")
    val Left(errors) = from(List(a, b), name = "", source = "s" * 101): @unchecked
    assertEquals(
      errors.toSet,
      Set[CatalogError](
        CatalogError.InvalidText("assembly name", 200),
        CatalogError.InvalidText("assembly source", 100),
        CatalogError.NonPositiveLength(a.name, 0),
        CatalogError.DuplicateName(sn("dup"))
      )
    )
    assertEquals(errors.size, 4)
  }

  test("no sequences and bad text are reported together") {
    val Left(errors) = from(Nil, name = ""): @unchecked
    assertEquals(
      errors.toSet,
      Set[CatalogError](CatalogError.NoSequences, CatalogError.InvalidText("assembly name", 200))
    )
  }

  private val nameGen: Gen[SequenceName] =
    Gen.choose(1, 3).flatMap(n => Gen.listOfN(n, Gen.oneOf("abc".toList)).map(cs => sn(cs.mkString)))
  private val seqGen: Gen[RefSequence] = for {
    n <- nameGen
    len <- Gen.choose(-2L, 100L)
    aliases <- Gen.listOf(nameGen)
  } yield RefSequence(n, len, aliases)

  property("accepted registrations have all names and aliases distinct and positive lengths") {
    forAll(Gen.listOf(seqGen)) { seqs =>
      from(seqs) match {
        case Right(r) =>
          val all = r.sequences.flatMap(s => s.name :: s.aliases)
          all.distinct.size == all.size && r.sequences.nonEmpty && r.sequences.forall(_.length > 0)
        case Left(_) => true
      }
    }
  }

  property("registrations with a repeated name or alias are rejected") {
    forAll(Gen.listOf(seqGen)) { seqs =>
      val all = seqs.flatMap(s => s.name :: s.aliases)
      val hasDup = all.distinct.size != all.size
      !hasDup || from(seqs).isLeft
    }
  }
}
