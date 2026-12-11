package genomebrowser.api

import io.circe.Json
import io.circe.jawn.parse

/** Expected jbrowse-config for `CatalogFixtures.tiny`, shared by the builder and HTTP suites. */
object JBrowseConfigGolden {
  private val text =
    """{"assembly":{"name":"GCF_000000001.1","displayName":"Spikeus testensis spike","aliases":["spike"],
      |  "sequence":{"type":"ReferenceSequenceTrack","trackId":"GCF_000000001.1-refseq","name":"Reference sequence",
      |    "adapter":{"type":"BgzipFastaAdapter",
      |      "fastaLocation":{"uri":"/data/GCF_000000001.1/sequence/genomic.fna.gz","locationType":"UriLocation"},
      |      "faiLocation":{"uri":"/data/GCF_000000001.1/sequence/genomic.fna.gz.fai","locationType":"UriLocation"},
      |      "gziLocation":{"uri":"/data/GCF_000000001.1/sequence/genomic.fna.gz.gzi","locationType":"UriLocation"}}},
      |  "refNameAliases":{"adapter":{"type":"RefNameAliasAdapter",
      |      "location":{"uri":"/data/GCF_000000001.1/sequence/aliases.txt","locationType":"UriLocation"}}}},
      | "tracks":[{"type":"FeatureTrack","trackId":"annotations-ncbi-refseq-test1","name":"NCBI RefSeq · TEST1",
      |   "category":["Annotation"],"assemblyNames":["GCF_000000001.1"],
      |   "adapter":{"type":"Gff3TabixAdapter",
      |     "gffGzLocation":{"uri":"/data/GCF_000000001.1/ncbi-refseq-test1/genes.gff.gz","locationType":"UriLocation"},
      |     "index":{"location":{"uri":"/data/GCF_000000001.1/ncbi-refseq-test1/genes.gff.gz.tbi","locationType":"UriLocation"},"indexType":"TBI"}},
      |   "displays":[{"type":"LinearBasicDisplay","displayId":"annotations-ncbi-refseq-test1-LinearBasicDisplay",
      |     "jexlFilters":["get(feature,'type')!='cDNA_match'","get(feature,'type')!='EST_match'","get(feature,'type')!='match'","get(feature,'type')!='match_part'","get(feature,'type')!='nucleotide_match'","get(feature,'type')!='protein_match'","get(feature,'type')!='translated_nucleotide_match'","get(feature,'type')!='nucleotide_to_protein_match'","get(feature,'type')!='expressed_sequence_match'"]}]}],
      | "text_search_adapters":[{"type":"TrixTextSearchAdapter","textSearchAdapterId":"annotations-ncbi-refseq-test1-index",
      |   "ixFilePath":{"uri":"/data/GCF_000000001.1/ncbi-refseq-test1/trix/genes.gff.gz.ix","locationType":"UriLocation"},
      |   "ixxFilePath":{"uri":"/data/GCF_000000001.1/ncbi-refseq-test1/trix/genes.gff.gz.ixx","locationType":"UriLocation"},
      |   "assemblyNames":["GCF_000000001.1"],"tracks":["annotations-ncbi-refseq-test1"]}],
      | "default_track_ids":["annotations-ncbi-refseq-test1"]}""".stripMargin

  val tiny: Json = parse(text).fold(e => throw e, (j: Json) => j)
}
