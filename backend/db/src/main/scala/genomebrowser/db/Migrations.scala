package genomebrowser.db

import cats.effect.Sync
import org.flywaydb.core.Flyway

import javax.sql.DataSource

object Migrations {
  // Keep in sync with genomebrowser.testkit.TestDatabase.MigrationLocation (testkit cannot depend on db).
  val Location: String = "classpath:db/migration"

  /** Applies pending migrations; returns the number applied. Raises FlywayException on failure. */
  def migrate[F[_]: Sync](dataSource: DataSource): F[Int] =
    Sync[F].blocking {
      Flyway
        .configure()
        .dataSource(dataSource)
        .locations(Location)
        .cleanDisabled(true)
        .validateMigrationNaming(true)
        .load()
        .migrate()
        .migrationsExecuted
    }
}
