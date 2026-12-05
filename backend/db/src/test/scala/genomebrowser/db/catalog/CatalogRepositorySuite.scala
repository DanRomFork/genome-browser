package genomebrowser.db.catalog

import genomebrowser.db.catalog.CatalogTestSupport.*
import genomebrowser.domain.catalog.*
import genomebrowser.testkit.DatabaseSuite

class CatalogRepositorySuite extends DatabaseSuite {
  private def acc(s: String): Accession = Accession.from(s).fold(e => fail(e.message), identity)

  dbTest("an empty catalog lists nothing") { xa =>
    CatalogRepository.database(xa).listAssemblies.map(assertEquals(_, Nil))
  }

  dbTest("register tiny, then findAssembly returns it with sequence and alias order") { xa =>
    for {
      _ <- CatalogRegistrar.database(xa).register(tiny)
      found <- CatalogRepository.database(xa).findAssembly(tiny.accession)
    } yield {
      val a = found.getOrElse(fail("assembly not found"))
      assertEquals(a.accession, tiny.accession)
      assertEquals(a.name, "spike")
      assertEquals(a.source, "NCBI RefSeq")
      assertEquals(a.organism, tiny.organism)
      assertEquals(a.sequences, tiny.sequences)
      assertEquals(
        a.sequences.map(s => (s.name.value, s.length, s.aliases.map(_.value))),
        List(
          ("NC_000001.1", 5000L, List("1", "CM900001.1", "chr1")),
          ("NC_000002.1", 3000L, List("2", "CM900002.1", "chr2")),
          ("NW_000003.1", 800L, List("scaffold3", "JAAAAA900003.1"))
        )
      )
      assertEquals(
        a.annotationSets.map(s => (s.id.value, s.source, s.release, s.isDefault)),
        List(("ncbi-refseq-test1", "NCBI RefSeq", "TEST1", true))
      )
      assertEquals(a.defaultSet.map(_.id.value), Some("ncbi-refseq-test1"))
    }
  }

  dbTest("listAssemblies returns the same assembly as findAssembly") { xa =>
    val repo = CatalogRepository.database(xa)
    for {
      _ <- CatalogRegistrar.database(xa).register(tiny)
      all <- repo.listAssemblies
      one <- repo.findAssembly(tiny.accession)
    } yield assertEquals(all, one.toList)
  }

  dbTest("sequence order follows registration order, not name order") { xa =>
    val reversed = tiny.sequences.reverse
    for {
      _ <- CatalogRegistrar.database(xa).register(variant(sequences = reversed))
      a <- CatalogRepository.database(xa).findAssembly(tiny.accession)
    } yield assertEquals(a.map(_.sequences.map(_.name.value)), Some(reversed.map(_.name.value)))
  }

  dbTest("a sequence with no aliases comes back with an empty list") { xa =>
    val bare = List(RefSequence(SequenceName.from("only").toOption.get, 7, Nil))
    for {
      _ <- CatalogRegistrar.database(xa).register(variant(sequences = bare))
      a <- CatalogRepository.database(xa).findAssembly(tiny.accession)
    } yield assertEquals(a.map(_.sequences), Some(bare))
  }

  dbTest("an unknown accession gives None") { xa =>
    for {
      _ <- CatalogRegistrar.database(xa).register(tiny)
      r <- CatalogRepository.database(xa).findAssembly(acc("GCF_999999999.9"))
    } yield assertEquals(r, None)
  }

  dbTest("a GCA accession with the same digits is a different, unknown assembly") { xa =>
    for {
      _ <- CatalogRegistrar.database(xa).register(tiny)
      r <- CatalogRepository.database(xa).findAssembly(acc("GCA_000000001.1"))
    } yield assertEquals(r, None)
  }

  dbTest("listAssemblies is ordered by scientific name, then accession") { xa =>
    val reg = CatalogRegistrar.database(xa)
    for {
      _ <- reg.register(variant(accession = "GCF_000000001.1", organismName = "Zeta", taxonId = 3))
      _ <- reg.register(variant(accession = "GCF_000000009.1", organismName = "Alpha", taxonId = 1))
      _ <- reg.register(variant(accession = "GCF_000000002.1", organismName = "Alpha", taxonId = 1))
      all <- CatalogRepository.database(xa).listAssemblies
    } yield assertEquals(
      all.map(a => (a.organism.scientificName, a.accession.value)),
      List(("Alpha", "GCF_000000002.1"), ("Alpha", "GCF_000000009.1"), ("Zeta", "GCF_000000001.1"))
    )
  }

  dbTest("each assembly gets only its own sequences and sets") { xa =>
    val reg = CatalogRegistrar.database(xa)
    val other = List(RefSequence(SequenceName.from("solo").toOption.get, 1, Nil))
    for {
      _ <- reg.register(tiny)
      _ <- reg.register(variant(accession = "GCF_000000002.1", sequences = other, setId = "other", release = "O"))
      all <- CatalogRepository.database(xa).listAssemblies
    } yield {
      assertEquals(all.map(_.sequences.size), List(3, 1))
      assertEquals(all.map(_.annotationSets.map(_.id.value)), List(List("ncbi-refseq-test1"), List("other")))
    }
  }

  dbTest("annotation sets come back in import order, only the first is default") { xa =>
    val reg = CatalogRegistrar.database(xa)
    for {
      _ <- reg.register(tiny)
      _ <- reg.register(variant(setId = "r2", release = "R2"))
      a <- CatalogRepository.database(xa).findAssembly(tiny.accession)
    } yield {
      val sets = a.toList.flatMap(_.annotationSets)
      assertEquals(sets.map(s => (s.id.value, s.isDefault)), List(("ncbi-refseq-test1", true), ("r2", false)))
    }
  }
}
