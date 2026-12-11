package genomebrowser.api.catalog

import genomebrowser.api.generated.definitions.JBrowseConfig
import genomebrowser.domain.annotation.AlignmentTypes
import genomebrowser.domain.catalog.{AnnotationSet, Assembly, DataLayout}
import io.circe.syntax.*
import io.circe.{Json, JsonObject}

object JBrowseConfigBuilder {
  def build(a: Assembly): JBrowseConfig =
    JBrowseConfig(
      assembly = obj(assembly(a)),
      tracks = a.annotationSets.map(s => obj(track(a, s))).toVector,
      textSearchAdapters = a.annotationSets.map(s => obj(textSearchAdapter(a, s))).toVector,
      defaultTrackIds = a.defaultSet.map(s => DataLayout.trackId(s.id)).toVector
    )

  private def obj(j: Json): Map[String, Json] = j.asObject.getOrElse(JsonObject.empty).toMap

  private def uri(path: String): Json =
    Json.obj("uri" -> s"${DataLayout.UrlPrefix}/$path".asJson, "locationType" -> "UriLocation".asJson)

  private def assembly(a: Assembly): Json = {
    val acc = a.accession.value
    val dir = DataLayout.sequenceDir(a.accession)
    val files = DataLayout.SequenceFiles
    Json.obj(
      "name" -> acc.asJson,
      "displayName" -> s"${a.organism.scientificName} ${a.name}".asJson,
      "aliases" -> List(a.name).asJson,
      "sequence" -> Json.obj(
        "type" -> "ReferenceSequenceTrack".asJson,
        "trackId" -> s"$acc-refseq".asJson,
        "name" -> "Reference sequence".asJson,
        "adapter" -> Json.obj(
          "type" -> "BgzipFastaAdapter".asJson,
          "fastaLocation" -> uri(s"$dir/${files.Fasta}"),
          "faiLocation" -> uri(s"$dir/${files.Fai}"),
          "gziLocation" -> uri(s"$dir/${files.Gzi}")
        )
      ),
      "refNameAliases" -> Json.obj(
        "adapter" -> Json.obj(
          "type" -> "RefNameAliasAdapter".asJson,
          "location" -> uri(s"$dir/${files.Aliases}")
        )
      )
    )
  }

  private def track(a: Assembly, s: AnnotationSet): Json = {
    val dir = DataLayout.annotationDir(a.accession, s.id)
    Json.obj(
      "type" -> "FeatureTrack".asJson,
      "trackId" -> DataLayout.trackId(s.id).asJson,
      "name" -> s"${s.source} · ${s.release}".asJson,
      "category" -> List("Annotation").asJson,
      "assemblyNames" -> List(a.accession.value).asJson,
      "adapter" -> Json.obj(
        "type" -> "Gff3TabixAdapter".asJson,
        "gffGzLocation" -> uri(s"$dir/${DataLayout.AnnotationFiles.Gff}"),
        "index" -> Json.obj(
          "location" -> uri(s"$dir/${DataLayout.AnnotationFiles.Tbi}"),
          "indexType" -> "TBI".asJson
        )
      ),
      // JBrowse 4.3.0 reads jexlFilters only from the display config, without the `jexl:` prefix; the filters are ANDed.
      "displays" -> List(
        Json.obj(
          "type" -> "LinearBasicDisplay".asJson,
          "displayId" -> s"${DataLayout.trackId(s.id)}-LinearBasicDisplay".asJson,
          "jexlFilters" -> AlignmentTypes.All.map(t => s"get(feature,'type')!='$t'").asJson
        )
      ).asJson
    )
  }

  private def textSearchAdapter(a: Assembly, s: AnnotationSet): Json = {
    val dir = DataLayout.annotationDir(a.accession, s.id)
    val trackId = DataLayout.trackId(s.id)
    Json.obj(
      "type" -> "TrixTextSearchAdapter".asJson,
      "textSearchAdapterId" -> s"$trackId-index".asJson,
      "ixFilePath" -> uri(s"$dir/${DataLayout.AnnotationFiles.TrixIx}"),
      "ixxFilePath" -> uri(s"$dir/${DataLayout.AnnotationFiles.TrixIxx}"),
      "assemblyNames" -> List(a.accession.value).asJson,
      "tracks" -> List(trackId).asJson
    )
  }
}
