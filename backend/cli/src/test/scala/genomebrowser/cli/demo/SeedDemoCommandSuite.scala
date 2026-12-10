package genomebrowser.cli.demo

import cats.data.NonEmptyList
import cats.effect.{ExitCode, IO}
import cats.syntax.all.*
import com.monovore.decline.{Command, Help}
import doobie.*
import doobie.implicits.*
import genomebrowser.cli.Main
import genomebrowser.cli.accounts.SiteUrl
import genomebrowser.cli.register.ImportFixtures.{TestConsole, fakeEnv}
import genomebrowser.db.accounts.*
import genomebrowser.db.catalog.{CatalogRegistrar, CatalogRepository}
import genomebrowser.db.comments.*
import genomebrowser.domain.accounts.{EmailAddress, NewAccount, PasswordHasher}
import genomebrowser.domain.catalog.{Accession, AssemblyRegistration, DataLayout}
import genomebrowser.domain.comments.*
import genomebrowser.testkit.{AnnotationFixtures, CatalogFixtures, DatabaseSuite}

import java.io.{ByteArrayOutputStream, PrintStream}
import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path}
import java.sql.DriverManager
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID
import java.util.zip.GZIPOutputStream
import scala.concurrent.duration.*

class SeedDemoCommandSuite extends DatabaseSuite {
  import SeedDemoCommandSuite.*

  override def munitIOTimeout: FiniteDuration = 5.minutes

  private val realNow1 = Instant.parse("2026-12-10T12:34:56.789Z")
  private val realNow2 = Instant.parse("2026-12-12T08:01:02Z")
  private val site = SiteUrl.from("https://demo.example").get
  private val acc: Accession = AnnotationFixtures.tinyAssembly
  private val unreachable = Map("DB_URL" -> "jdbc:postgresql://localhost:1/x", "DB_USER" -> "u", "DB_PASSWORD" -> "p")
  private val tables = List("thread", "comment", "comment_revision", "app_user", "invite", "password_reset", "session")

  private val plan: DemoPlan = DemoPlan.build(DemoTestSupport.tiny, DemoTestSupport.tinyIndex) match {
    case Right(p) => p
    case Left(es) => throw new IllegalStateException(es.mkString("; "))
  }
  private def baseOf(now: Instant): Instant = now.truncatedTo(ChronoUnit.MINUTES).minus(28, ChronoUnit.DAYS)
  private def thread(key: String): PlannedThread = plan.threads.find(_.scenario == key).get
  private val planComments: Int = plan.threads.size + plan.threads.flatMap(_.events).count {
    case _: PlannedEvent.Reply => true
    case _                     => false
  }

  // ---- harness

  private final class Harness(val xa: Transactor[IO], val dataDir: Path) {
    val hasher: IO[PasswordHasher[IO]] = Argon2PasswordHasher.create[IO](Argon2Params.Fast).widen
    val catalog: CatalogRepository[IO] = CatalogRepository.database[IO](xa)

    def register: IO[Unit] = CatalogRegistrar.database[IO](xa).register(CatalogFixtures.tiny).void

    /** Services around a fresh clock; the clock is what `execute` and the pre-seeding helpers move. */
    def servicesFor(now: Instant): IO[AnnotationIndexesToServices] =
      for {
        h <- hasher
        clock <- DemoClock.at(now)
        accounts <- AccountService.database[IO](xa, h, clock.now)
      } yield (indexes => DemoServices.database(xa, accounts, clock, indexes))

    def exec(
        now: Instant,
        assemblies: Option[NonEmptyList[Accession]] = None,
        dir: Path = dataDir
    ): IO[(ExitCode, TestConsole)] =
      servicesFor(now).flatMap { build =>
        val c = new TestConsole
        SeedDemoCommand.execute(assemblies, dir, now, catalog, build, site)(c).map(_ -> c)
      }

    /** Seeds a (partial) plan directly, as an interrupted earlier run would have. */
    def preseed(
        partial: DemoPlan,
        now: Instant = realNow1,
        onDone: (PlannedThread, ScenarioOutcome) => IO[Unit] = (_, _) => IO.unit
    ): IO[List[(PlannedThread, ScenarioOutcome)]] =
      servicesFor(now).flatMap { build =>
        val indexes = genomebrowser.db.annotation.AnnotationIndexes
          .fixed[IO](Map((acc, plan.set.id) -> DemoTestSupport.tinyIndex))
        new DemoSeeder(build(indexes)).seed(partial, baseOf(now), onDone)
      }

    def counts: IO[Map[String, Long]] =
      tables
        .traverse(t => Fragment.const(s"SELECT count(*) FROM $t").query[Long].unique.transact(xa).tupleLeft(t))
        .map(_.toMap)

    def n(sqlText: String): IO[Long] = Fragment.const(sqlText).query[Long].unique.transact(xa)

    def repo: CommentRepository[IO] = CommentRepository.database[IO](xa)

    def detail(id: ThreadId): IO[ThreadDetail] =
      repo.thread(id, None).map {
        case ThreadLookup.Found(d) => d
        case other                 => fail(s"expected the thread to be readable, got $other")
      }

    /** A real account made through the services, like a person who signed up. */
    def makeUser(email: String, name: String, now: Instant = realNow1): IO[genomebrowser.domain.accounts.UserId] =
      for {
        h <- hasher
        accounts <- AccountService.database[IO](xa, h, IO.pure(now))
        inv <- AdminAccounts.database[IO](xa, IO.pure(now)).createInvite(EmailAddress.from(email).toOption.get)
        token = inv match {
          case InviteResult.Issued(i) => i.token
          case other                  => fail(other.toString)
        }
        signed <- accounts.signUp(
          NewAccount.from(token.value, email, name, "correct horse battery", acceptTerms = true).toOption.get
        )
      } yield signed match {
        case SignUpResult.SignedUp(u, _) => u.id
        case other                       => fail(other.toString)
      }
  }

  private type AnnotationIndexesToServices = genomebrowser.db.annotation.AnnotationIndexes[IO] => DemoServices

  private def harness(body: Harness => IO[Any]): IO[Unit] =
    AnnotationFixtures.dataDir.use { dir =>
      database().rollback { xa =>
        val h = new Harness(xa, dir)
        h.register *> body(h).void
      }
    }

  private def gzip(lines: List[String]): Array[Byte] = {
    val bo = new ByteArrayOutputStream()
    val gz = new GZIPOutputStream(bo)
    gz.write((lines.mkString("\n") + "\n").getBytes(StandardCharsets.UTF_8))
    gz.close()
    bo.toByteArray
  }

  private def setDir(dataDir: Path): Path = dataDir.resolve(DataLayout.annotationDir(acc, AnnotationFixtures.tinySet))

  private def parse(args: String*): Either[Help, IO[ExitCode]] =
    Command("genome-browser", "t")(Main.main).parse(args.toList)

  private def capture(io: IO[ExitCode]): IO[Out] = IO.defer {
    val (oo, oe) = (System.out, System.err)
    val (bo, be) = (new ByteArrayOutputStream(), new ByteArrayOutputStream())
    IO(System.setOut(new PrintStream(bo, true, "UTF-8"))) *> IO(System.setErr(new PrintStream(be, true, "UTF-8"))) *>
      io.guarantee(IO(System.setOut(oo)) *> IO(System.setErr(oe))).map { code =>
        Out(code, bo.toString("UTF-8").linesIterator.toList, be.toString("UTF-8").linesIterator.toList)
      }
  }

  private def allText(c: TestConsole): String = (c.stdout ++ c.stderr).mkString("\n")

  // ---- 1. first run

  test("first run on the tiny fixture: exit 0, 8 threads, every comment, edit, placeholder and the deleted account") {
    harness { h =>
      for {
        res <- h.exec(realNow1)
        (code, c) = res
        base = baseOf(realNow1)
        cnt <- h.counts
        details <- plan.threads.traverse(t => h.detail(t.request.id).tupleLeft(t))
        summaryPage <- h.repo.listThreads(acc, None)
        dbComments <- h.n("SELECT count(*) FROM comment")
        editsInDb <- h.n("SELECT count(*) FROM comment_revision")
        personalHits <- personalHits(h, List("dana@demo.test", "Dana Whitfield"))
        deletedUsers <- h.n("SELECT count(*) FROM app_user WHERE status = 'deleted'")
        activeDemo <- h.n("SELECT count(*) FROM app_user WHERE status = 'active' AND email LIKE '%@demo.test'")
      } yield {
        assertEquals(code, ExitCode.Success, c.stderr.mkString("\n"))
        assertEquals(plan.threads.size, 8)
        assertEquals(plan.skipped, Nil)
        assertEquals(cnt("thread"), 8L)
        // Every planned comment exists once (hidden and deleted ones stay as rows).
        assertEquals(dbComments, planComments.toLong)
        assertEquals(cnt("comment"), planComments.toLong)
        // Summary line is consistent with the database.
        val summary = c.stderr.find(_.startsWith(s"${acc.value}: ")).getOrElse(fail(c.stderr.toString))
        assert(summary.contains("8 threads (8 new)"), summary)
        assert(summary.contains(s"$dbComments comments"), s"summary '$summary' vs $dbComments comment rows")
        assertEquals(editsInDb, plan.threads.flatMap(_.events).count(_.isInstanceOf[PlannedEvent.Edit]).toLong)

        // timestamps
        val inRange = (i: Instant) => !i.isBefore(base) && i.isBefore(realNow1)
        details.foreach { case (t, d) =>
          assert(inRange(d.createdAt), s"${t.scenario} createdAt ${d.createdAt}")
          assert(inRange(d.lastActivityAt), s"${t.scenario} lastActivityAt ${d.lastActivityAt}")
          d.comments.foreach { cm =>
            assert(inRange(cm.createdAt), s"${t.scenario} comment ${cm.createdAt}")
            cm.editedAt.foreach(e => assert(inRange(e), s"${t.scenario} edited ${cm.editedAt}"))
          }
        }

        // feature contexts and server-computed labels
        details.foreach { case (t, d) =>
          assertEquals(d.featureContext.map(_.label), t.featureLabel, t.scenario)
          assertEquals((d.span.start, d.span.end), (t.request.start, t.request.end), t.scenario)
        }
        assert(details.exists(_._2.featureContext.isDefined))
        assert(details.exists(_._2.featureContext.isEmpty))
        assertEquals(
          details.find(_._1.scenario == "exon-minus").flatMap(_._2.featureContext.map(_.label)),
          Some("exon 1 of transcript XM_900003.1 (gene orxB)")
        )

        // list order: the long thread was active last
        val page = summaryPage.getOrElse(fail("assembly unknown"))
        assertEquals(page.threads.size, 8)
        assertEquals(page.threads.head.id, thread("long-thread").request.id)
        assertEquals(page.threads.map(_.id).toSet, plan.threads.map(_.request.id).toSet)
        assertEquals(page.threads.map(_.lastActivityAt), page.threads.map(_.lastActivityAt).sorted.reverse)

        // sessions, accounts
        assertEquals(cnt("session"), 0L)
        assertEquals(deletedUsers, 1L)
        assertEquals(activeDemo, 5L)
        assertEquals(personalHits.filter(_._3 > 0), Nil)

        // stdout: exactly one TSV line per thread
        assertEquals(c.stdout.size, 8)
        assertEquals(
          c.stdout,
          plan.threads.map(t => s"https://demo.example/t/${t.request.id.value}\t${acc.value}\t${t.locus}\t${t.title}")
        )
        // outcome lines
        plan.threads.foreach(t => assert(c.stderr.contains(s"${acc.value} ${t.scenario}: created"), c.stderr.toString))

        // no secrets, no non-demo emails
        val text = allText(c)
        val emails = "[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+".r.findAllIn(text).toList
        assert(emails.forall(_.endsWith("@demo.test")), emails.toString)
        assertEquals("[A-Za-z0-9_-]{43}".r.findAllIn(text).toList, Nil)
        assert(!text.toLowerCase.contains("password"), text)
      }
    }
  }

  test("first run: edits, hidden and deleted placeholders, and the deleted user in the thread detail") {
    harness { h =>
      for {
        res <- h.exec(realNow1)
        (code, c) = res
        details <- plan.threads.traverse(t => h.detail(t.request.id).tupleLeft(t))
        gm = thread("gene-model")
        edits = plan.threads.flatMap(t => t.events.collect { case e: PlannedEvent.Edit => t -> e })
        histories <- edits.traverse { case (t, e) =>
          val d = details.find(_._1 == t).get._2
          val id = e.target match {
            case CommentRef.Opener        => d.comments.head.id
            case CommentRef.ReplyRef(key) => DemoPlan.commentId(acc, t.scenario, key)
          }
          h.repo.revisions(id).map(r => (t, e, r))
        }
        gmEdits = gm.events.collect { case e: PlannedEvent.Edit => e }
      } yield {
        assertEquals(code, ExitCode.Success, c.stderr.toString)
        // gene-model: one comment reaches revision 3 through edits 2 and 3
        assertEquals(gmEdits.map(_.revision.value), List(2, 3))
        histories.foreach { case (t, e, r) =>
          r match {
            case RevisionsLookup.Found(vs) =>
              assert(
                vs.exists(v => v.revision == e.revision && v.body == e.body),
                s"${t.scenario} r${e.revision.value}"
              )
              assertEquals(vs.map(_.revision.value), (1 to vs.size).toList)
              assertEquals(vs.map(_.createdAt), vs.map(_.createdAt).sorted)
              assertEquals(vs.map(_.createdAt).distinct.size, vs.size, s"${t.scenario} increasing")
            case other => fail(s"${t.scenario}: expected Found, got $other")
          }
        }
        val gmRevs = histories.collect { case (t, _, RevisionsLookup.Found(vs)) if t == gm => vs.size }
        assert(gmRevs.contains(3), gmRevs.toString)

        // hidden
        val hides = plan.threads.flatMap(t => t.events.collect { case e: PlannedEvent.Hide => t -> e })
        assertEquals(hides.size, 1)
        hides.foreach { case (t, e) =>
          val d = details.find(_._1 == t).get._2
          val id = e.target match {
            case CommentRef.ReplyRef(k) => DemoPlan.commentId(acc, t.scenario, k); case _ => fail("opener")
          }
          val view = d.comments.find(_.id == id).get
          assertEquals(view.status, CommentStatus.Hidden)
          assertEquals((view.body, view.author), (None, None))
          assert(d.comments.exists(_.status == CommentStatus.Visible))
          assert(d.comments.indexWhere(_.id == id) < d.comments.lastIndexWhere(_.status == CommentStatus.Visible))
        }
        // deleted
        val dels = plan.threads.flatMap(t => t.events.collect { case e: PlannedEvent.Delete => t -> e })
        assertEquals(dels.size, 2)
        dels.foreach { case (t, e) =>
          val d = details.find(_._1 == t).get._2
          val id = e.target match {
            case CommentRef.ReplyRef(k) => DemoPlan.commentId(acc, t.scenario, k); case _ => d.comments.head.id
          }
          val view = d.comments.find(_.id == id).get
          assertEquals(view.status, CommentStatus.Deleted)
          assertEquals((view.body, view.author), (None, None))
        }
        // deleted user
        val departed = details.find(_._1.scenario == "departed").get._2
        val visible = departed.comments.filter(_.status == CommentStatus.Visible)
        assertEquals(visible.size, departed.comments.size)
        assert(visible.exists(_.author.contains(Author.DeletedUser)))
        assert(visible.exists(_.author.exists(_.isInstanceOf[Author.Named])), "Kenji's reply keeps his name")
        assertEquals(
          visible.flatMap(_.author).collect { case Author.Named(n) => n.value }.distinct.size,
          1
        )
      }
    }
  }

  // ---- 2. re-run

  test("re-run with a later real now: exit 0, already there for all 8, no row changes") {
    harness { h =>
      for {
        first <- h.exec(realNow1)
        before <- h.counts
        second <- h.exec(realNow2)
        after <- h.counts
        third <- h.exec(realNow1)
        after3 <- h.counts
        lastActivity1 <- h.repo.listThreads(acc, None)
      } yield {
        assertEquals(first._1, ExitCode.Success)
        List(second, third).foreach { case (code, c) =>
          assertEquals(code, ExitCode.Success, c.stderr.toString)
          plan.threads.foreach(t =>
            assert(c.stderr.contains(s"${acc.value} ${t.scenario}: already there"), c.stderr.toString)
          )
          assertEquals(c.stderr.count(_.endsWith(": already there")), 8)
          assert(c.stderr.exists(_.contains("8 threads (0 new)")), c.stderr.toString)
          assertEquals(c.stdout, first._2.stdout)
        }
        assertEquals(after, before)
        assertEquals(after3, before)
        assertEquals(before("session"), 0L)
        assertEquals(lastActivity1.map(_.threads.size), Some(8))
      }
    }
  }

  // ---- 3. half-finished

  test("recovery: only some threads and replies pre-created, the run completes the rest and a second is a no-op") {
    harness { h =>
      val partialThreads = List(
        thread("gene-model").copy(events = thread("gene-model").events.take(1)),
        thread("long-thread").copy(events = thread("long-thread").events.take(3)),
        thread("exon-minus").copy(events = Nil)
      )
      for {
        pre <- h.preseed(plan.copy(threads = partialThreads))
        beforeCounts <- h.counts
        res <- h.exec(realNow2)
        (code, c) = res
        cnt <- h.counts
        again <- h.exec(realNow2)
        cnt2 <- h.counts
        dbComments <- h.n("SELECT count(*) FROM comment")
        users <- h.n("SELECT count(*) FROM app_user WHERE email LIKE '%@demo.test' OR status = 'deleted'")
        revisionsOfGm <- {
          val e = thread("gene-model").events.collect { case e: PlannedEvent.Edit => e }.last
          val id = e.target match {
            case CommentRef.ReplyRef(k) => DemoPlan.commentId(acc, "gene-model", k); case _ => fail("x")
          }
          h.repo.revisions(id)
        }
      } yield {
        assert(pre.forall(_._2 == ScenarioOutcome.Created), pre.toString)
        assertEquals(beforeCounts("thread"), 3L)
        assertEquals(code, ExitCode.Success, c.stderr.toString)
        assertEquals(c.stderr.count(_.endsWith(": created")), 8, c.stderr.toString)
        assertEquals(cnt("thread"), 8L)
        assertEquals(dbComments, planComments.toLong)
        assertEquals(users, 6L) // five active demo users and the deleted one, each exactly once
        revisionsOfGm match {
          case RevisionsLookup.Found(vs) => assertEquals(vs.size, 3)
          case other                     => fail(other.toString)
        }
        assertEquals(again._1, ExitCode.Success)
        assertEquals(cnt2, cnt)
      }
    }
  }

  test(
    "recovery: Dana's thread exists and her account is still active, the run deletes her; a further run creates no account"
  ) {
    harness { h =>
      val departed = thread("departed")
      val noDeletion = departed.copy(events = departed.events.filterNot(_.isInstanceOf[PlannedEvent.DeleteAccount]))
      for {
        _ <- h.preseed(plan.copy(threads = List(noDeletion)))
        danaBefore <- h.n("SELECT count(*) FROM app_user WHERE email = 'dana@demo.test' AND status = 'active'")
        res <- h.exec(realNow2)
        danaActive <- h.n("SELECT count(*) FROM app_user WHERE email = 'dana@demo.test'")
        deleted <- h.n("SELECT count(*) FROM app_user WHERE status = 'deleted'")
        d <- h.detail(departed.request.id)
        before <- h.counts
        again <- h.exec(realNow1)
        after <- h.counts
        deletedAfter <- h.n("SELECT count(*) FROM app_user WHERE status = 'deleted'")
        danaRows <- h.n("SELECT count(*) FROM app_user WHERE email = 'dana@demo.test'")
        hits <- personalHits(h, List("dana@demo.test", "Dana Whitfield"))
      } yield {
        assertEquals(danaBefore, 1L)
        assertEquals(res._1, ExitCode.Success, res._2.stderr.toString)
        assertEquals(danaActive, 0L) // email is released on deletion
        assertEquals(deleted, 1L)
        assert(d.comments.exists(_.author.contains(Author.DeletedUser)))
        assertEquals(again._1, ExitCode.Success, again._2.stderr.toString)
        assertEquals(after, before)
        assertEquals(deletedAfter, 1L)
        assertEquals(danaRows, 0L)
        assertEquals(hits.filter(_._3 > 0), Nil)
      }
    }
  }

  // ---- 4. conflicts

  test("conflict: scenario 1's id taken by different content gives exit 3 and the other 7 are seeded") {
    harness { h =>
      val first = thread("gene-model")
      for {
        uid <- h.makeUser("someone@example.org", "Someone")
        build <- h.servicesFor(realNow1)
        indexes = genomebrowser.db.annotation.AnnotationIndexes
          .fixed[IO](Map((acc, plan.set.id) -> DemoTestSupport.tinyIndex))
        other = NewThread
          .from(
            first.request.id.value,
            acc.value,
            first.request.sequence.value,
            first.request.start,
            first.request.end,
            "something else entirely",
            None
          )
          .fold(es => fail(es.toString), t => t)
        created <- build(indexes).comments.createThread(uid, other)
        res <- h.exec(realNow1)
        (code, c) = res
        threads <- h.n("SELECT count(*) FROM thread")
        body <- h.detail(first.request.id).map(_.comments.head.body.map(_.value))
        firstComments <- h.n(s"SELECT count(*) FROM comment WHERE thread_id = '${first.request.id.value}'")
      } yield {
        assert(created.isInstanceOf[CreateThreadResult.Created], created.toString)
        assertEquals(code, ExitCode(3), c.stderr.toString)
        assert(c.stderr.exists(l => l.startsWith(s"${acc.value} gene-model: conflict")), c.stderr.toString)
        assertEquals(c.stderr.count(_.endsWith(": created")), 7, c.stderr.toString)
        assert(c.stderr.exists(_.contains("1 conflict")), c.stderr.toString)
        assertEquals(threads, 8L)
        assertEquals(body, Some("something else entirely"))
        // no permalink for the conflicted thread, one for each of the 7 seeded
        assertEquals(c.stdout.size, 7, c.stdout.toString)
        assert(!c.stdout.exists(_.contains(first.request.id.value.toString)), c.stdout.toString)
        assertEquals(
          c.stdout.map(_.split("	").head),
          plan.threads.filterNot(_ == first).map(t => s"https://demo.example/t/${t.request.id.value}")
        )
        // the summary counts the 7 finished scenarios only
        val others = plan.threads.filterNot(_ == first)
        val replies = others.flatMap(_.events).count(_.isInstanceOf[PlannedEvent.Reply])
        val summary = c.stderr.find(_.startsWith(s"${acc.value}: ")).getOrElse(fail(c.stderr.toString))
        assert(summary.contains("7 threads (7 new)"), summary)
        assert(summary.contains(s"${7 + replies} comments"), summary)
        assert(summary.contains("1 conflict"), summary)
        // the conflicted thread was not touched: its only comment is the stranger's
        assertEquals(firstComments, 1L)
      }
    }
  }

  test("conflict: a demo thread hidden by hand gives exit 3, the others are already there") {
    harness { h =>
      val gm = thread("gene-model")
      for {
        _ <- h.exec(realNow1)
        d <- h.detail(gm.request.id)
        moderation = CommentAdmin.database[IO](h.xa, IO.pure(realNow1))
        _ <- d.comments.filter(_.status == CommentStatus.Visible).traverse(cm => moderation.hide(cm.id))
        lookup <- h.repo.thread(gm.request.id, None)
        before <- h.counts
        res <- h.exec(realNow2)
        after <- h.counts
      } yield {
        assertEquals(lookup, ThreadLookup.Gone)
        val (code, c) = res
        assertEquals(code, ExitCode(3), c.stderr.toString)
        assert(c.stderr.exists(_.startsWith(s"${acc.value} gene-model: conflict")), c.stderr.toString)
        assertEquals(c.stderr.count(_.endsWith(": already there")), 7, c.stderr.toString)
        assertEquals(after, before)
      }
    }
  }

  // ---- 5. exit 4, 2, 1

  private def assertNothingWritten(h: Harness): IO[Unit] =
    h.counts.map(cnt => assertEquals(cnt.filter(_._2 != 0L), Map.empty[String, Long]))

  test("exit 4, nothing written: no assembly registered") {
    AnnotationFixtures.dataDir.use { dir =>
      database().rollback { xa =>
        val h = new Harness(xa, dir)
        for {
          res <- h.exec(realNow1)
          _ <- assertNothingWritten(h)
        } yield {
          assertEquals(res._1, ExitCode(4))
          assertEquals(res._2.stdout, Nil)
          assert(res._2.stderr.exists(_.contains("import")), res._2.stderr.toString)
        }
      }
    }
  }

  test("exit 4, nothing written: unknown accession, alone or next to a known one") {
    harness { h =>
      val unknown = Accession.from("GCF_999999999.1").toOption.get
      for {
        a <- h.exec(realNow1, Some(NonEmptyList.one(unknown)))
        b <- h.exec(realNow1, Some(NonEmptyList.of(acc, unknown)))
        _ <- assertNothingWritten(h)
      } yield List(a, b).foreach { case (code, c) =>
        assertEquals(code, ExitCode(4))
        assertEquals(c.stdout, Nil)
        assert(c.stderr.exists(_.contains("GCF_999999999.1")), c.stderr.toString)
      }
    }
  }

  test("exit 4, nothing written: missing GFF names the path; missing manifest; empty data dir") {
    harness { h =>
      val dir = setDir(h.dataDir)
      for {
        _ <- IO.blocking(Files.delete(dir.resolve(DataLayout.AnnotationFiles.Gff)))
        gff <- h.exec(realNow1)
        _ <- IO.blocking(Files.delete(dir.resolve(DataLayout.AnnotationFiles.Manifest)))
        both <- h.exec(realNow1)
        _ <- IO.blocking {
          Files.write(dir.resolve(DataLayout.AnnotationFiles.Gff), gzip(AnnotationFixtures.tinyGffLines))
        }
        manifest <- h.exec(realNow1)
        empty <- IO.blocking(Files.createTempDirectory("empty-data")).flatMap(d => h.exec(realNow1, dir = d))
        _ <- assertNothingWritten(h)
      } yield {
        List(gff, both, manifest, empty).foreach { case (code, c) =>
          assertEquals(code, ExitCode(4), c.stderr.toString)
          assertEquals(c.stdout, Nil)
        }
        assert(gff._2.stderr.exists(l => l.contains("genes.gff.gz") && l.contains(acc.value)), gff._2.stderr.toString)
        assert(gff._2.stderr.exists(_.contains("--data-dir")), gff._2.stderr.toString)
        assert(manifest._2.stderr.exists(_.contains("manifest")), manifest._2.stderr.toString)
      }
    }
  }

  test("exit 1, nothing written: a malformed GFF line is reported with its line number") {
    harness { h =>
      val file = setDir(h.dataDir).resolve(DataLayout.AnnotationFiles.Gff)
      for {
        _ <- IO.blocking(Files.write(file, gzip(AnnotationFixtures.tinyGffLines :+ "NC_000001.1\tonly\tthree")))
        res <- h.exec(realNow1)
        _ <- assertNothingWritten(h)
      } yield {
        assertEquals(res._1, ExitCode(1), res._2.stderr.toString)
        assertEquals(res._2.stdout, Nil)
        assert(res._2.stderr.exists(l => l.contains("line") && l.contains(acc.value)), res._2.stderr.toString)
      }
    }
  }

  test("exit 2 through run for a malformed --assembly, before config or database access; stdout empty") {
    val bad = List("nope", "gcf_000000001.1", "GCF_1.1", "")
    bad.foldLeft(IO.unit) { (acc0, raw) =>
      acc0 *> capture(
        SeedDemoCommand.run(Some(NonEmptyList.one(raw)), java.nio.file.Paths.get("/nowhere"))(fakeEnv(unreachable))
      )
        .timeout(10.seconds)
        .map { o =>
          assertEquals(o.code, ExitCode(2), raw)
          assertEquals(o.stdout, Nil, raw)
          assert(o.stderr.nonEmpty, raw)
        }
    } *>
      // one bad value among good ones is still exit 2
      capture(
        SeedDemoCommand.run(Some(NonEmptyList.of("GCF_000000001.1", "nope")), java.nio.file.Paths.get("/nowhere"))(
          fakeEnv(unreachable)
        )
      ).timeout(10.seconds).map(o => assertEquals(o.code, ExitCode(2)))
  }

  test("run without DB_PASSWORD exits 1 with the message on stderr") {
    capture(SeedDemoCommand.run(None, java.nio.file.Paths.get("/nowhere"))(fakeEnv(Map.empty))).map { o =>
      assertEquals(o.code, ExitCode.Error)
      assertEquals(o.stdout, Nil)
      assertEquals(o.stderr, List("Missing DB_PASSWORD"))
    }
  }

  // ---- 6. wiring

  test("parsing: seed-demo, --assembly repeated and --data-dir are recognised; a stray argument is not") {
    assert(parse("seed-demo").isRight)
    assert(parse("seed-demo", "--assembly", "GCF_000000001.1").isRight)
    assert(parse("seed-demo", "--assembly", "A", "--assembly", "B", "--data-dir", "/x").isRight)
    assert(parse("seed-demo", "--data-dir").isLeft)
    assert(parse("seed-demo", "extra").isLeft)
    assert(parse("seed-e2e").isRight) // the older subcommands still parse
    assert(parse("invite", "create", "--email", "a@b.org").isRight)
  }

  test("run end to end against a real database: exit 0, then already there, stdout is only permalinks") {
    val db = database()
    val name = "cli_" + UUID.randomUUID().toString.replace("-", "")
    val url = db.jdbcUrl.replaceFirst("/[^/?]+(\\?|$)", s"/$name$$1")
    val vars =
      Map("DB_URL" -> url, "DB_USER" -> db.username, "DB_PASSWORD" -> db.password, "SITE_URL" -> "https://demo.example")
    IO.blocking {
      val admin = DriverManager.getConnection(db.jdbcUrl, db.username, db.password)
      try admin.createStatement().execute(s"CREATE DATABASE $name"): Unit
      finally admin.close()
    } *> genomebrowser.db.Database
      .transactor[IO](genomebrowser.db.DbConfig(url, db.username, db.password, 4))
      .use(xa =>
        genomebrowser.db.Migrations
          .migrate[IO](xa.kernel) *> CatalogRegistrar.database[IO](xa).register(CatalogFixtures.tiny).void
      ) *>
      AnnotationFixtures.dataDir.use { dir =>
        for {
          first <- capture(SeedDemoCommand.run(Some(NonEmptyList.one(acc.value)), dir)(fakeEnv(vars)))
          second <- capture(SeedDemoCommand.run(None, dir)(fakeEnv(vars)))
        } yield {
          assertEquals(first.code, ExitCode.Success, first.stderr.toString)
          assertEquals(first.stdout.size, 8)
          assert(first.stdout.forall(_.startsWith("https://demo.example/t/")), first.stdout.toString)
          assertEquals(second.code, ExitCode.Success, second.stderr.toString)
          assertEquals(second.stdout, first.stdout)
          assertEquals(second.stderr.count(_.endsWith(": already there")), 8)
        }
      }
  }

  // ---- 7. idempotency branches, driven through the seeder

  private def only(keys: String*): DemoPlan = plan.copy(threads = plan.threads.filter(t => keys.contains(t.scenario)))
  private def outcomes(rs: List[(PlannedThread, ScenarioOutcome)]): List[ScenarioOutcome] = rs.map(_._2)

  test(
    "replaying a finished plan: edit Stale at a revision >= r, AlreadyHidden and an already Deleted comment are done"
  ) {
    harness { h =>
      val p = only("gene-model", "snp", "promoter", "long-thread")
      for {
        first <- h.preseed(p)
        before <- h.counts
        second <- h.preseed(p, realNow2)
        after <- h.counts
        third <- h.preseed(p, realNow1.plusSeconds(7200))
      } yield {
        assertEquals(outcomes(first), List.fill(4)(ScenarioOutcome.Created))
        // gene-model replays edits 2 and 3 against a comment already at revision 3
        assertEquals(outcomes(second), List.fill(4)(ScenarioOutcome.AlreadyThere))
        assertEquals(outcomes(third), List.fill(4)(ScenarioOutcome.AlreadyThere))
        assertEquals(after, before)
      }
    }
  }

  test("edit Stale with a lower current revision is a conflict, and nothing is written") {
    harness { h =>
      val gm = thread("gene-model")
      val noEdits = gm.copy(events = gm.events.filterNot(_.isInstanceOf[PlannedEvent.Edit]))
      // a plan that wants revision 3 on a comment that is still at revision 1
      val onlyRevision3 = gm.copy(events = gm.events.filter {
        case e: PlannedEvent.Edit => e.revision.value == 3
        case _                    => true
      })
      for {
        first <- h.preseed(plan.copy(threads = List(noEdits)))
        before <- h.counts
        second <- h.preseed(plan.copy(threads = List(onlyRevision3)), realNow2)
        after <- h.counts
      } yield {
        assertEquals(outcomes(first), List(ScenarioOutcome.Created))
        assertEquals(second.size, 1)
        second.head._2 match {
          case ScenarioOutcome.Conflict(r) => assert(r.contains("edited elsewhere"), r)
          case other                       => fail(s"expected a conflict, got $other")
        }
        assertEquals(after, before)
      }
    }
  }

  test("edit Gone with a later planned delete is done: replaying an edit of a comment the script deletes afterwards") {
    harness { h =>
      val pr = thread("promoter")
      val opener = pr.author
      val body = CommentBody.from("an early edit of the opener").toOption.get
      val early = PlannedEvent.Edit(CommentRef.Opener, opener, Revision.First.next, body, pr.at + 1.second)
      val withEdit = pr.copy(events = (early :: pr.events).sortBy(_.at))
      for {
        _ <- h.preseed(only("promoter")) // the opener is already deleted
        before <- h.counts
        res <- h.preseed(plan.copy(threads = List(withEdit)), realNow2)
        after <- h.counts
      } yield {
        assertEquals(outcomes(res), List(ScenarioOutcome.AlreadyThere))
        assertEquals(after, before)
      }
    }
  }

  test("an edit of a removed comment with no later removal in the plan is a conflict") {
    harness { h =>
      val pr = thread("promoter")
      val body = CommentBody.from("an edit that comes after the delete").toOption.get
      val late = PlannedEvent.Edit(CommentRef.Opener, pr.author, Revision.First.next, body, pr.events.last.at + 1.hour)
      for {
        _ <- h.preseed(only("promoter"))
        res <- h.preseed(plan.copy(threads = List(pr.copy(events = pr.events :+ late))), realNow2)
      } yield res.head._2 match {
        case ScenarioOutcome.Conflict(_) => ()
        case other                       => fail(s"expected a conflict, got $other")
      }
    }
  }

  test("onDone fires after each scenario, in plan order, before the next scenario writes") {
    harness { h =>
      for {
        seen <- cats.effect.Ref.of[IO, List[(String, Long)]](Nil)
        _ <- h.preseed(
          plan,
          onDone = (t, _) => h.n("SELECT count(*) FROM thread").flatMap(n => seen.update(_ :+ (t.scenario -> n)))
        )
        log <- seen.get
      } yield assertEquals(log, plan.threads.map(_.scenario).zipWithIndex.map { case (k, i) => k -> (i + 1).toLong })
    }
  }

  test(
    "two assemblies in one run: each gets 8 threads and its own deleted departed user; a re-run is all already there"
  ) {
    harness { h =>
      val acc2 = Accession.from("GCF_000000002.1").toOption.get
      val reg2 = AssemblyRegistration
        .from(
          acc2,
          "spike two",
          CatalogFixtures.tiny.source,
          CatalogFixtures.tiny.organism,
          CatalogFixtures.tiny.sequences,
          CatalogFixtures.tiny.annotationSet
        )
        .fold(es => fail(es.toString), r => r)
      val dir2 = h.dataDir.resolve(DataLayout.annotationDir(acc2, AnnotationFixtures.tinySet))
      for {
        _ <- CatalogRegistrar.database[IO](h.xa).register(reg2)
        _ <- IO.blocking {
          Files.createDirectories(dir2)
          val src = setDir(h.dataDir)
          List(DataLayout.AnnotationFiles.Gff, DataLayout.AnnotationFiles.Manifest).foreach(f =>
            Files.copy(src.resolve(f), dir2.resolve(f))
          )
        }
        first <- h.exec(realNow1)
        cnt <- h.counts
        deleted <- h.n("SELECT count(*) FROM app_user WHERE status = 'deleted'")
        again <- h.exec(realNow2)
        cnt2 <- h.counts
        hits <- personalHits(h, List("dana@demo.test", "Dana Whitfield"))
        p1 <- h.repo.listThreads(acc, None)
        p2 <- h.repo.listThreads(acc2, None)
      } yield {
        val (code, c) = first
        assertEquals(code, ExitCode.Success, c.stderr.toString)
        assertEquals(c.stdout.size, 16, c.stdout.toString)
        assertEquals(c.stdout.count(_.split("\t")(1) == acc.value), 8)
        assertEquals(c.stdout.count(_.split("\t")(1) == acc2.value), 8)
        assertEquals(c.stdout.map(_.split("\t").head).distinct.size, 16)
        assert(c.stderr.exists(_.startsWith(s"${acc.value}: 8 threads (8 new)")), c.stderr.toString)
        assert(c.stderr.exists(_.startsWith(s"${acc2.value}: 8 threads (8 new)")), c.stderr.toString)
        assertEquals(cnt("thread"), 16L)
        assertEquals(cnt("comment"), 2L * planComments)
        assertEquals(cnt("session"), 0L)
        // each assembly has its own departed user
        assertEquals(deleted, 2L)
        assertEquals(p1.map(_.threads.size), Some(8))
        assertEquals(p2.map(_.threads.size), Some(8))
        assertEquals(again._1, ExitCode.Success, again._2.stderr.toString)
        assertEquals(again._2.stderr.count(_.endsWith(": already there")), 16)
        assertEquals(cnt2, cnt)
        assertEquals(hits.filter(_._3 > 0), Nil)
      }
    }
  }

  private def personalHits(h: Harness, needles: List[String]): IO[List[(String, String, Long)]] =
    for {
      cols <- sql"""SELECT table_name, column_name FROM information_schema.columns
                    WHERE table_schema = 'public' AND data_type IN ('text', 'character varying')"""
        .query[(String, String)]
        .to[List]
        .transact(h.xa)
      hits <- cols.traverse { case (t, c) =>
        val cond = needles.map(n => s""""$c" ILIKE '%$n%'""").mkString(" OR ")
        Fragment
          .const(s"""SELECT count(*) FROM "$t" WHERE $cond""")
          .query[Long]
          .unique
          .transact(h.xa)
          .map(k => (t, c, k))
      }
    } yield hits
}

object SeedDemoCommandSuite {
  final case class Out(code: ExitCode, stdout: List[String], stderr: List[String])
}
