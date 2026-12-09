package genomebrowser.api

import cats.MonadThrow
import cats.effect.std.Env
import cats.syntax.all.*
import genomebrowser.db.EnvVars

import java.nio.file.{Path, Paths}
import scala.util.Try

/** `dataDir` is where imports put `<accession>/<set>/genes.gff.gz`; the API reads it, mounted read-only. */
final case class DataConfig(dataDir: Path)

object DataConfig {
  def load[F[_]: Env: MonadThrow]: F[DataConfig] =
    EnvVars
      .optional[F, Path]("DATA_DIR", "/data")(raw => Try(Paths.get(raw)).toOption.filter(_ => raw.nonEmpty))
      .map(DataConfig(_))
}
