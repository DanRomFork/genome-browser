package genomebrowser.domain.annotation

import genomebrowser.domain.Span
import genomebrowser.domain.catalog.SequenceName

/** A top-level feature (no `Parent`): gene, pseudogene, a parentless tRNA, and so on. */
final case class GeneFeature(
    id: String,
    featureType: String,
    sequence: SequenceName,
    span: Span,
    strand: Strand,
    name: String,
    geneDbId: Option[String]
)
