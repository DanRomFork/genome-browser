package genomebrowser.api

import cats.effect.Async
import cats.syntax.all.*
import genomebrowser.db.annotation.{AnnotationIndexes, IndexLookup}
import genomebrowser.db.catalog.CatalogRepository
import genomebrowser.domain.catalog.{Accession, AnnotationSetId}
import org.typelevel.log4cats.{Logger, LoggerFactory}

import java.util.Locale

object AnnotationWarmup {

  /** Leaves a log line for every Unavailable, so a 503 never goes unexplained. */
  def logging[F[_]: Async](underlying: AnnotationIndexes[F], log: Logger[F]): AnnotationIndexes[F] =
    new AnnotationIndexes[F] {
      override def lookup(assembly: Accession, set: AnnotationSetId): F[IndexLookup] =
        underlying.lookup(assembly, set).flatTap {
          case IndexLookup.Unavailable(error) =>
            log.error(s"Annotation index ${assembly.value}/${set.value} unavailable: ${error.message}")
          case _ => Async[F].unit
        }
    }

  /** One lookup per registered set, in turn, so the first feature PUT does not wait for the file. Never fails. */
  def run[F[_]: Async: LoggerFactory](catalog: CatalogRepository[F], indexes: AnnotationIndexes[F]): F[Unit] = {
    val log = LoggerFactory[F].getLoggerFromName("genomebrowser.api.AnnotationWarmup")
    val warm = catalog.listAssemblies.flatMap(_.traverse_ { assembly =>
      assembly.annotationSets.traverse_ { set =>
        Async[F].monotonic.flatMap { start =>
          indexes.lookup(assembly.accession, set.id).flatMap {
            case IndexLookup.Available(index) =>
              Async[F].monotonic.flatMap { end =>
                val seconds = String.format(Locale.ROOT, "%.1f", Double.box((end - start).toMillis / 1000.0))
                log.info(
                  s"Annotation index ${assembly.accession.value}/${set.id.value}: ${index.geneCount} genes, ${index.hostCount} transcripts, $seconds s"
                )
              }
            case IndexLookup.Unavailable(_) => Async[F].unit // logged by the decorator
          }
        }
      }
    })
    warm.handleErrorWith(e => log.error(e)("Annotation warm-up failed"))
  }
}
