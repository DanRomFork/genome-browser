package genomebrowser.api.catalog

import genomebrowser.api.JBrowseConfigGolden
import genomebrowser.api.generated.definitions.JBrowseConfig
import genomebrowser.domain.annotation.AlignmentTypes
import genomebrowser.domain.catalog.*
import io.circe.Json
import io.circe.syntax.*
import munit.FunSuite

import java.time.Instant

class JBrowseConfigBuilderSuite extends FunSuite {
  private def ok[A](e: Either[CatalogError, A]): A = e.fold(x => fail(x.message), identity)
  private def seq(n: String, len: Long, aliases: String*) =
    RefSequence(ok(SequenceName.from(n)), len, aliases.toList.map(a => ok(SequenceName.from(a))))

  private def set(id: String, release: String, default: Boolean, at: String) =
    AnnotationSet(ok(AnnotationSetId.from(id)), "NCBI RefSeq", release, default, Instant.parse(at))

  private val test1 = set("ncbi-refseq-test1", "TEST1", default = true, "2026-12-05T10:00:00Z")
  private val test2 = set("ncbi-refseq-test2", "TEST2", default = false, "2026-12-06T10:00:00Z")

  private def tiny(sets: AnnotationSet*) = Assembly(
    ok(Accession.from("GCF_000000001.1")),
    "spike",
    "NCBI RefSeq",
    Organism("Spikeus testensis", ok(TaxonId.from(900000))),
    List(
      seq("NC_000001.1", 5000, "1", "CM900001.1", "chr1"),
      seq("NC_000002.1", 3000, "2", "CM900002.1", "chr2"),
      seq("NW_000003.1", 800, "scaffold3", "JAAAAA900003.1")
    ),
    sets.toList
  )

  private def json(c: JBrowseConfig): Json = c.asJson

  private def ids(j: Json, field: String, key: String): List[String] =
    j.hcursor.downField(field).values.toList.flatten.flatMap(_.hcursor.get[String](key).toOption)

  private def uris(j: Json): List[String] =
    j.fold(
      Nil,
      _ => Nil,
      _ => Nil,
      _ => Nil,
      _.toList.flatMap(uris),
      _.toList.flatMap { case (k, v) =>
        if (k == "uri") v.asString.toList else uris(v)
      }
    )

  test("golden JSON for the tiny fixture") {
    val expected = JBrowseConfigGolden.tiny
    assertEquals(json(JBrowseConfigBuilder.build(tiny(test1))), expected)
  }

  test("two sets give two tracks and two adapters in order, default only in default_track_ids") {
    val j = json(JBrowseConfigBuilder.build(tiny(test1, test2)))
    assertEquals(ids(j, "tracks", "trackId"), List("annotations-ncbi-refseq-test1", "annotations-ncbi-refseq-test2"))
    assertEquals(
      ids(j, "text_search_adapters", "textSearchAdapterId"),
      List("annotations-ncbi-refseq-test1-index", "annotations-ncbi-refseq-test2-index")
    )
    assertEquals(
      j.hcursor.downField("text_search_adapters").values.toList.flatten.map(_.hcursor.get[List[String]]("tracks")),
      List(Right(List("annotations-ncbi-refseq-test1")), Right(List("annotations-ncbi-refseq-test2")))
    )
    assertEquals(j.hcursor.get[List[String]]("default_track_ids"), Right(List("annotations-ncbi-refseq-test1")))
    assertEquals(ids(j, "tracks", "name"), List("NCBI RefSeq · TEST1", "NCBI RefSeq · TEST2"))
  }

  test("the default set need not be first") {
    val j = json(JBrowseConfigBuilder.build(tiny(test1.copy(isDefault = false), test2.copy(isDefault = true))))
    assertEquals(j.hcursor.get[List[String]]("default_track_ids"), Right(List("annotations-ncbi-refseq-test2")))
  }

  test("zero sets give empty arrays and no default tracks") {
    val c = JBrowseConfigBuilder.build(tiny())
    assertEquals(c.tracks, Vector.empty)
    assertEquals(c.textSearchAdapters, Vector.empty)
    assertEquals(c.defaultTrackIds, Vector.empty)
    val j = json(c)
    assertEquals(j.hcursor.downField("tracks").focus, Some(Json.arr()))
    assertEquals(j.hcursor.downField("text_search_adapters").focus, Some(Json.arr()))
    assertEquals(j.hcursor.downField("default_track_ids").focus, Some(Json.arr()))
    assert(j.hcursor.downField("assembly").succeeded)
  }

  test("each feature track hides every alignment type through display-level jexlFilters, ANDed") {
    val j = json(JBrowseConfigBuilder.build(tiny(test1, test2)))
    val tracks = j.hcursor.downField("tracks").values.toList.flatten
    assertEquals(tracks.size, 2)
    tracks.foreach { t =>
      val trackId = t.hcursor.get[String]("trackId").getOrElse(fail("no trackId"))
      val displays = t.hcursor.downField("displays").values.toList.flatten
      assertEquals(displays.size, 1, trackId)
      val d = displays.head.hcursor
      assertEquals(d.get[String]("type"), Right("LinearBasicDisplay"))
      assertEquals(d.get[String]("displayId"), Right(s"$trackId-LinearBasicDisplay"))
      assertEquals(
        d.get[List[String]]("jexlFilters"),
        Right(AlignmentTypes.All.map(ty => s"get(feature,'type')!='$ty'"))
      )
      // JBrowse 4.3.0: no `jexl:` prefix in the display slot; filters live on the display, not the track.
      d.get[List[String]]("jexlFilters").getOrElse(Nil).foreach(f => assert(!f.startsWith("jexl:"), f))
      assertEquals(t.hcursor.downField("jexlFilters").succeeded, false)
    }
  }

  test("every uri starts with /data/<accession>/") {
    val j = json(JBrowseConfigBuilder.build(tiny(test1, test2)))
    val all = uris(j)
    assertEquals(all.size, 3 + 1 + 2 * (2 + 2)) // fasta/fai/gzi + aliases + per set: gff/tbi + ix/ixx
    all.foreach(u => assert(u.startsWith("/data/GCF_000000001.1/"), u))
  }
}
