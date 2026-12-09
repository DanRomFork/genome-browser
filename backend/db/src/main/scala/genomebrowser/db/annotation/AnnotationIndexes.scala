package genomebrowser.db.annotation

import cats.Applicative
import cats.effect.{Async, Deferred, Ref}
import cats.syntax.all.*
import genomebrowser.domain.annotation.AnnotationIndex
import genomebrowser.domain.catalog.{Accession, AnnotationSetId, DataLayout}

import java.nio.file.{Path, Paths}

sealed trait IndexLookup

object IndexLookup {
  final case class Available(index: AnnotationIndex) extends IndexLookup
  final case class Unavailable(error: AnnotationReadError) extends IndexLookup
}

trait AnnotationIndexes[F[_]] {
  def lookup(assembly: Accession, set: AnnotationSetId): F[IndexLookup]
}

object AnnotationIndexes {
  private type Key = (Accession, AnnotationSetId)

  /** Loads on first use and keeps the index (sets are immutable, D4). Concurrent first lookups share one load. A
    * failure is returned to all waiters, removed, and retried on the next lookup. The load is uncancelable, and the
    * entry is removed before waiters are released.
    */
  def files[F[_]: Async](dataDir: Path): F[AnnotationIndexes[F]] =
    cached[F](AnnotationFiles.read[F](dataDir, _, _))

  /** The cache around any loader; `files` uses the real one, tests count, block or fail loads. */
  private[db] def cached[F[_]: Async](
      loader: (Accession, AnnotationSetId) => F[Either[AnnotationReadError, AnnotationIndex]]
  ): F[AnnotationIndexes[F]] =
    Ref.of[F, Map[Key, Deferred[F, IndexLookup]]](Map.empty).map { state =>
      new AnnotationIndexes[F] {
        override def lookup(assembly: Accession, set: AnnotationSetId): F[IndexLookup] = {
          val key = (assembly, set)
          state.get.flatMap {
            case entries if entries.contains(key) => entries(key).get
            case _                                => loadOrJoin(key)
          }
        }

        // Uncancelable: cancelling the owner or shutting down waits for an in-flight parse (about 1 s for a large
        // set), by design. Waiters can still be cancelled through poll.
        private def loadOrJoin(key: Key): F[IndexLookup] =
          Async[F].uncancelable { poll =>
            Deferred[F, IndexLookup].flatMap { fresh =>
              state
                .modify { entries =>
                  entries.get(key) match {
                    case Some(existing) => (entries, Left(existing))
                    case None           => (entries + (key -> fresh), Right(()))
                  }
                }
                .flatMap {
                  case Left(existing) => poll(existing.get)
                  case Right(_)       => load(key, fresh)
                }
            }
          }

        private def load(key: Key, entry: Deferred[F, IndexLookup]): F[IndexLookup] =
          loader(key._1, key._2).attempt
            .map[IndexLookup] {
              case Right(Right(index)) => IndexLookup.Available(index)
              case Right(Left(error))  => IndexLookup.Unavailable(error)
              case Left(e)             =>
                IndexLookup.Unavailable(
                  AnnotationReadError.Unreadable(
                    Paths.get(DataLayout.annotationDir(key._1, key._2), DataLayout.AnnotationFiles.Gff),
                    e.toString
                  )
                )
            }
            .flatTap {
              case _: IndexLookup.Unavailable => state.update(_ - key)
              case _                          => Async[F].unit
            }
            .flatTap(entry.complete)
      }
    }

  /** Already-built indexes; any other key is Unavailable(Missing). Used by seed-demo and tests. */
  def fixed[F[_]: Applicative](indexes: Map[(Accession, AnnotationSetId), AnnotationIndex]): AnnotationIndexes[F] =
    new AnnotationIndexes[F] {
      override def lookup(assembly: Accession, set: AnnotationSetId): F[IndexLookup] = {
        val found: IndexLookup = indexes.get((assembly, set)) match {
          case Some(index) => IndexLookup.Available(index)
          case None        =>
            IndexLookup.Unavailable(
              AnnotationReadError.Missing(
                Paths.get(DataLayout.annotationDir(assembly, set), DataLayout.AnnotationFiles.Gff)
              )
            )
        }
        found.pure[F]
      }
    }
}
