package genomebrowser.db.annotation

import genomebrowser.domain.annotation.GffError

import java.nio.file.Path

sealed trait AnnotationReadError { def message: String }

object AnnotationReadError {

  /** manifest.tsv is missing: the import did not finish. */
  final case class NotImported(path: Path) extends AnnotationReadError {
    def message: String = s"$path is missing; the import did not finish or the data directory is not mounted"
  }

  final case class Missing(path: Path) extends AnnotationReadError {
    def message: String = s"$path is missing"
  }

  final case class Malformed(path: Path, error: GffError) extends AnnotationReadError {
    def message: String = s"$path line ${error.line}: ${error.message}"
  }

  final case class Unreadable(path: Path, cause: String) extends AnnotationReadError {
    def message: String = s"$path cannot be read: $cause"
  }
}
