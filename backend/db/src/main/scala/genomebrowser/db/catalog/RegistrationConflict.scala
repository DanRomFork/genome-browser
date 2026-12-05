package genomebrowser.db.catalog

sealed trait RegistrationConflict {
  def message: String
}

object RegistrationConflict {
  final case class OrganismMismatch(taxonId: Int, existing: String, requested: String) extends RegistrationConflict {
    def message: String = s"taxon $taxonId is already registered as '$existing', not '$requested'"
  }

  final case class TaxonMismatch(accession: String, existing: Int, requested: Int) extends RegistrationConflict {
    def message: String = s"assembly $accession is already registered under taxon $existing, not $requested"
  }

  final case class AssemblyMismatch(accession: String, field: String) extends RegistrationConflict {
    def message: String = s"assembly $accession is already registered with a different $field"
  }

  final case class SequencesMismatch(accession: String) extends RegistrationConflict {
    def message: String = s"assembly $accession is already registered with different sequences"
  }

  final case class AnnotationSetMismatch(accession: String, id: String) extends RegistrationConflict {
    def message: String = s"annotation set $id of $accession is already registered with a different source or release"
  }

  final case class DuplicateRelease(accession: String, source: String, release: String, existingId: String)
      extends RegistrationConflict {
    def message: String = s"$accession already has release '$release' from '$source' as annotation set $existingId"
  }

  case object ConcurrentRegistration extends RegistrationConflict {
    def message: String = "another registration of the same data ran at the same time; re-run to retry"
  }
}
