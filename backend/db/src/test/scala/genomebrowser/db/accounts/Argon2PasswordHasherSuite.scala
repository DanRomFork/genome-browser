package genomebrowser.db.accounts

import cats.effect.IO
import cats.syntax.all.*
import genomebrowser.domain.accounts.*
import munit.CatsEffectSuite

import scala.concurrent.duration.*

class Argon2PasswordHasherSuite extends CatsEffectSuite {
  override def munitIOTimeout: FiniteDuration = 2.minutes

  private def np(s: String) = NewPassword.from(s).fold(e => fail(e.message), identity)
  private def pw(s: String) = Password.attempt(s).getOrElse(fail("attempt"))

  private val fast = Argon2PasswordHasher.create[IO](Argon2Params.Fast)
  private val prod = Argon2PasswordHasher.create[IO](Argon2Params.Production)

  test("parameter constants") {
    assertEquals(Argon2Params.Production, Argon2Params(19456, 2, 1))
    assertEquals(Argon2Params.Fast, Argon2Params(16, 1, 1))
  }

  test("Production hash has the expected PHC prefix and verifies") {
    for {
      h <- prod
      hash <- h.hash(np("correct horse battery"))
      ok <- h.verify(pw("correct horse battery"), hash)
      bad <- h.verify(pw("correct horse batterz"), hash)
    } yield {
      assert(hash.value.startsWith("$argon2id$v=19$m=19456,t=2,p=1$"), hash.value)
      assert(ok)
      assert(!bad)
      assert(!h.needsRehash(hash))
    }
  }

  test("Production verify takes well under a second") {
    for {
      h <- prod
      hash <- h.hash(np("correct horse battery"))
      t0 <- IO.monotonic
      _ <- h.verify(pw("correct horse battery"), hash)
      t1 <- IO.monotonic
    } yield assert((t1 - t0) < 1.second, s"took ${t1 - t0}")
  }

  test("Fast round trip, wrong password, case sensitivity") {
    for {
      h <- fast
      hash <- h.hash(np("correct horse battery"))
      ok <- h.verify(pw("correct horse battery"), hash)
      wrong <- h.verify(pw("Correct horse battery"), hash)
      empty <- h.verify(pw(""), hash)
    } yield {
      assert(ok); assert(!wrong); assert(!empty)
      assert(hash.value.startsWith("$argon2id$v=19$m=16,t=1,p=1$"), hash.value)
    }
  }

  test("two hashes of one password differ (random salt) yet both verify") {
    for {
      h <- fast
      a <- h.hash(np("correct horse battery"))
      b <- h.hash(np("correct horse battery"))
      va <- h.verify(pw("correct horse battery"), b)
      vb <- h.verify(pw("correct horse battery"), a)
    } yield {
      assertNotEquals(a.value, b.value)
      assert(va && vb)
    }
  }

  test("hash output has 16-byte salt and 32-byte digest") {
    for {
      h <- fast
      hash <- h.hash(np("correct horse battery"))
    } yield {
      val parts = hash.value.split('$')
      val dec = java.util.Base64.getDecoder
      assertEquals(dec.decode(parts(4)).length, 16)
      assertEquals(dec.decode(parts(5)).length, 32)
    }
  }

  test("a Fast hash verifies under a Production hasher and needsRehash is true; own hashes false") {
    for {
      f <- fast
      p <- prod
      hash <- f.hash(np("correct horse battery"))
      ok <- p.verify(pw("correct horse battery"), hash)
      bad <- p.verify(pw("nope nope nope nope"), hash)
      ph <- p.hash(np("correct horse battery"))
      okFast <- f.verify(pw("correct horse battery"), ph)
    } yield {
      assert(ok); assert(!bad); assert(okFast)
      assert(p.needsRehash(hash))
      assert(!f.needsRehash(hash))
      assert(f.needsRehash(ph))
      assert(!p.needsRehash(ph))
    }
  }

  test("needsRehash is true for a different version, output length, or unparsable hash") {
    for {
      f <- fast
    } yield {
      def h(s: String) = PasswordHash.from(s).get
      assert(f.needsRehash(h("$argon2id$v=16$m=16,t=1,p=1$c29tZXNhbHRzb21lc2FsdA$" + "A" * 43)))
      assert(f.needsRehash(h("$argon2id$v=19$m=16,t=1,p=1$c29tZXNhbHRzb21lc2FsdA$" + "A" * 22))) // 16-byte output
      assert(f.needsRehash(h("$argon2id$v=19$m=16,t=2,p=1$c29tZXNhbHRzb21lc2FsdA$" + "A" * 43)))
      assert(f.needsRehash(h("$argon2id$v=19$m=16,t=1,p=2$c29tZXNhbHRzb21lc2FsdA$" + "A" * 43)))
      assert(f.needsRehash(h("$argon2id$garbage")))
      assert(f.needsRehash(h("$argon2id$")))
    }
  }

  test("NFKC-equivalent inputs verify") {
    for {
      h <- fast
      hash <- h.hash(np("ｐａｓｓｗｏｒｄ１２３４"))
      ok <- h.verify(pw("password1234"), hash)
      okFull <- h.verify(pw("ｐassword1234"), hash)
      composed <- h.hash(np("Café au lait!!"))
      okC <- h.verify(pw("Café au lait!!"), composed)
    } yield assert(ok && okFull && okC)
  }

  test("unicode and long passwords round trip") {
    for {
      h <- fast
      s = "🧬 pass ünïcödé " * 10
      hash <- h.hash(np(s))
      ok <- h.verify(pw(s), hash)
      long <- h.hash(np("x" * 256))
      okLong <- h.verify(pw("x" * 256), long)
      tooLong <- h.verify(pw("x" * 255), long)
    } yield assert(ok && okLong && !tooLong)
  }

  test("verify of a malformed stored hash does not report success") {
    for {
      h <- fast
      r <- h.verify(pw("whatever password"), PasswordHash.from("$argon2id$garbage").get).attempt
    } yield assert(r.fold(_ => true, b => !b))
  }

  test("many parallel hashes complete (concurrency bound does not deadlock) and all verify") {
    for {
      h <- fast
      hashes <- (1 to 64).toList.parTraverse(i => h.hash(np(s"password number $i xx")))
      oks <- hashes.zipWithIndex.parTraverse { case (x, i) => h.verify(pw(s"password number ${i + 1} xx"), x) }
    } yield assert(oks.forall(identity))
  }

  test("parallel Production hashing completes and does not starve the compute pool") {
    for {
      h <- prod
      hash <- h.hash(np("correct horse battery"))
      maxGap <- IO.ref(0.millis)
      ticker = IO.monotonic.flatMap { start =>
        def loop(last: FiniteDuration): IO[Nothing] =
          IO.sleep(5.millis) *> IO.monotonic.flatMap { now =>
            maxGap.update(g => if ((now - last) > g) now - last else g) *> loop(now)
          }
        loop(start)
      }
      work = (1 to 16).toList.parTraverse(_ => h.verify(pw("correct horse battery"), hash))
      oks <- ticker.background.use(_ => work)
      gap <- maxGap.get
    } yield {
      assert(oks.forall(identity))
      // If hashing blocked the compute threads the ticker would stall; the bound is generous for slow timers and loaded CI.
      assert(gap < 500.millis, s"longest gap between ticks was $gap")
    }
  }

  test("cancelled hashing releases its permit") {
    for {
      h <- prod
      hash <- h.hash(np("correct horse battery"))
      _ <- (1 to 12).toList.parTraverse_(_ =>
        h.verify(pw("correct horse battery"), hash).timeoutTo(1.milli, IO.pure(true))
      )
      ok <- h.verify(pw("correct horse battery"), hash).timeout(30.seconds)
    } yield assert(ok)
  }

  test("SecretTokens: 43-char url-safe, unique across many") {
    for {
      ts <- (1 to 2000).toList.traverse(_ => SecretTokens.generate[IO])
    } yield {
      assert(ts.forall(t => t.value.matches(SecretToken.PatternString)))
      assertEquals(ts.map(_.value).distinct.size, 2000)
      assertEquals(ts.map(_.hash).distinct.size, 2000)
    }
  }

  test("SecretTokens: parallel generation is safe and unique") {
    (1 to 2000).toList
      .parTraverse(_ => SecretTokens.generate[IO])
      .map(ts => assertEquals(ts.map(_.value).toSet.size, 2000))
  }

  test("SecretTokens: bits look random (all 64 base64 symbols appear, last char limited by 32-byte padding)") {
    SecretTokens.generate[IO].replicateA(500).map { ts =>
      val chars = ts.flatMap(_.value).toSet
      assert(chars.size >= 60, chars.size.toString)
      // 43rd char of a 32-byte encoding only carries 4 bits: one of 16 symbols
      assert(ts.map(_.value.last).toSet.size <= 16)
    }
  }
}
