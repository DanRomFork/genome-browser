package genomebrowser.db.annotation

import cats.effect.Sync
import cats.syntax.all.*
import genomebrowser.domain.annotation.AnnotationIndex
import genomebrowser.domain.catalog.{Accession, AnnotationSetId, DataLayout}

import java.io.{BufferedReader, InputStreamReader}
import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path}
import java.util.zip.GZIPInputStream
import scala.jdk.CollectionConverters.*
import scala.util.Using

object AnnotationFiles {

  /** `<dataDir>/<acc>/<set>/genes.gff.gz` through GZIPInputStream (reads BGZF in full), on the blocking pool. Requires
    * manifest.tsv. The resolved path must stay under dataDir.
    */
  def read[F[_]: Sync](
      dataDir: Path,
      assembly: Accession,
      set: AnnotationSetId
  ): F[Either[AnnotationReadError, AnnotationIndex]] =
    Sync[F]
      .blocking(readNow(dataDir, assembly, set))
      .handleError(e => Left(AnnotationReadError.Unreadable(dataDir, e.toString)))

  private def readNow(
      dataDir: Path,
      assembly: Accession,
      set: AnnotationSetId
  ): Either[AnnotationReadError, AnnotationIndex] = {
    val root = dataDir.toAbsolutePath.normalize
    val setDir = root.resolve(DataLayout.annotationDir(assembly, set)).normalize
    val manifest = setDir.resolve(DataLayout.AnnotationFiles.Manifest)
    val gff = setDir.resolve(DataLayout.AnnotationFiles.Gff)
    // Defence in depth: the id types already forbid ".." and "/". The check is lexical and does not resolve symlinks.
    if (!setDir.startsWith(root)) Left(AnnotationReadError.Unreadable(setDir, "outside the data directory"))
    else if (!Files.isRegularFile(manifest)) Left(AnnotationReadError.NotImported(manifest))
    else if (!Files.isRegularFile(gff)) Left(AnnotationReadError.Missing(gff))
    else
      // The file stream is its own resource, so it is closed even when the gzip header is bad.
      Using(Files.newInputStream(gff)) { file =>
        Using(new BufferedReader(new InputStreamReader(new GZIPInputStream(file), StandardCharsets.UTF_8))) { reader =>
          AnnotationIndex.build(reader.lines().iterator().asScala)
        }
      }.flatten.fold(
        e => Left(AnnotationReadError.Unreadable(gff, e.toString)),
        _.left.map(AnnotationReadError.Malformed(gff, _))
      )
  }

}
