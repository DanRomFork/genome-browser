package genomebrowser.testkit

import cats.syntax.all.*
import doobie.implicits.*

class TestDatabaseSuite extends DatabaseSuite {

  test("container runs PostgreSQL 18") {
    sql"select version()".query[String].unique.transact(database().transactor).map { v =>
      assert(v.contains("PostgreSQL 18"), v)
    }
  }

  test("flyway ran against the empty location: history table exists and is empty") {
    sql"select count(*) from flyway_schema_history"
      .query[Long]
      .unique
      .transact(database().transactor)
      .assertEquals(0L)
  }

  test("btree_gist and citext extensions are available") {
    sql"select count(*) from pg_available_extensions where name in ('btree_gist', 'citext')"
      .query[Long]
      .unique
      .transact(database().transactor)
      .assertEquals(2L)
  }

  test("rollback transactor isolates writes from the committing transactor") {
    for {
      _ <- database().rollback { xa =>
        (sql"create table t_iso (x int)".update.run *> sql"insert into t_iso values (1)".update.run)
          .transact(xa) *>
          sql"select count(*) from t_iso".query[Long].unique.transact(xa).assertEquals(1L)
      }
      n <- sql"select count(*) from information_schema.tables where table_name = 't_iso'"
        .query[Long]
        .unique
        .transact(database().transactor)
    } yield assertEquals(n, 0L)
  }

  test("failed transact inside rollback is rolled back to its savepoint and the connection keeps working") {
    database().rollback { xa =>
      for {
        _ <- sql"create table t_sp (x int primary key)".update.run.transact(xa)
        _ <- sql"insert into t_sp values (1)".update.run.transact(xa)
        r <- (sql"insert into t_sp values (2)".update.run *> sql"insert into t_sp values (1)".update.run)
          .transact(xa)
          .attempt
        n <- sql"select count(*) from t_sp".query[Long].unique.transact(xa)
        one <- sql"select 1".query[Int].unique.transact(xa)
      } yield {
        assert(r.isLeft, s"expected duplicate-key failure, got $r")
        assertEquals(n, 1L)
        assertEquals(one, 1)
      }
    }
  }

  test("concurrent transacts on one rollback transactor are serialised") {
    database().rollback { xa =>
      sql"create table t_conc (x int)".update.run.transact(xa) *>
        (1 to 20).toList.parTraverse_(i => sql"insert into t_conc values ($i)".update.run.transact(xa)) *>
        sql"select count(*) from t_conc".query[Long].unique.transact(xa).assertEquals(20L)
    }
  }

  dbTest("dbTest provides a working rollback transactor") { xa =>
    sql"select 1".query[Int].unique.transact(xa).assertEquals(1)
  }
}
