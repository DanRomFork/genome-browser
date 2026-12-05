package genomebrowser.domain.catalog

import java.time.Instant

final case class AnnotationSet(
    id: AnnotationSetId,
    source: String,
    release: String,
    isDefault: Boolean,
    importedAt: Instant
)
