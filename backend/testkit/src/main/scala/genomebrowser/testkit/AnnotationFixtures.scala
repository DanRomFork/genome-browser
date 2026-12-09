package genomebrowser.testkit

import cats.effect.{IO, Resource}
import genomebrowser.domain.annotation.AnnotationIndex
import genomebrowser.domain.catalog.{Accession, AnnotationSetId, DataLayout}

import java.io.{BufferedReader, InputStreamReader}
import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path}
import java.util.Comparator
import java.util.zip.GZIPInputStream
import scala.jdk.CollectionConverters.*
import scala.util.Using

/** The annotation of `test/fixtures/tiny`, which is on the testkit classpath. */
object AnnotationFixtures {
  private val ResourcePath = "/GCF_000000001.1_spike_genomic.gff.gz"

  private def bytes: Array[Byte] =
    Using.resource(getClass.getResourceAsStream(ResourcePath))(_.readAllBytes())

  val tinyAssembly: Accession = CatalogFixtures.tiny.accession
  val tinySet: AnnotationSetId = CatalogFixtures.tiny.annotationSet.id

  val tinyGffLines: List[String] =
    Using.resource(
      new BufferedReader(
        new InputStreamReader(new GZIPInputStream(getClass.getResourceAsStream(ResourcePath)), StandardCharsets.UTF_8)
      )
    )(_.lines().iterator().asScala.toList)

  val tinyIndex: AnnotationIndex =
    AnnotationIndex
      .build(tinyGffLines)
      .fold(e => throw new IllegalStateException(s"tiny fixture line ${e.line}: ${e.message}"), identity)

  /** A temporary data dir holding the fixture as `<acc>/<set>/genes.gff.gz` and `manifest.tsv`; deleted on release. */
  def dataDir: Resource[IO, Path] =
    Resource.make(IO.blocking {
      val dir = Files.createTempDirectory("annotation-fixtures")
      val setDir = dir.resolve(DataLayout.annotationDir(tinyAssembly, tinySet))
      Files.createDirectories(setDir)
      Files.write(setDir.resolve(DataLayout.AnnotationFiles.Gff), bytes)
      Files.writeString(setDir.resolve(DataLayout.AnnotationFiles.Manifest), "annotation_release\tTEST1\n")
      dir
    })(dir =>
      IO.blocking(
        Using.resource(Files.walk(dir))(
          _.sorted(Comparator.reverseOrder[Path]()).iterator().asScala.foreach(Files.delete)
        )
      )
    )
}
