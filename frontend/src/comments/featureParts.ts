import type { FeaturePart } from '../api/comments'

export interface PlainFeature {
  /** The GFF `ID` attribute. */
  id: unknown
  start: number
  end: number
  hasParent: boolean
  /** The GFF type, and the strand as JBrowse gives it: 1, -1, or 0 / missing when unstranded. */
  type: unknown
  strand: unknown
  children: { type: unknown; start: number; end: number }[]
}

export interface PartHit {
  part: 'exon' | 'intron'
  start: number
  end: number
}

export interface FeatureItem {
  label: string
  featureId: string
  part: FeaturePart
  start: number
  end: number
}

const PRINTABLE_ASCII = /^[\x21-\x7e]{1,255}$/

/** The exon children, de-duplicated by span and sorted by start. */
function exonsOf(feature: PlainFeature): { start: number; end: number }[] {
  const seen = new Set<string>()
  const exons: { start: number; end: number }[] = []
  for (const child of feature.children) {
    if (child.type !== 'exon') continue
    const key = `${String(child.start)}:${String(child.end)}`
    if (seen.has(key)) continue
    seen.add(key)
    exons.push({ start: child.start, end: child.end })
  }
  return exons.sort((a, b) => a.start - b.start || a.end - b.end)
}

/**
 * The exon containing a base, or the intron containing it, 0-based and half-open. Introns are the gaps between
 * consecutive exons in genomic order, and none where they touch or overlap: the server's ExonHost.intron rule. Exons are
 * checked first, so a base inside a long exon is never an intron. Spans are genomic, so the strand does not matter here.
 */
export function partAt(feature: PlainFeature, bp: number): PartHit | undefined {
  const exons = exonsOf(feature)
  const exon = exons.find((e) => bp >= e.start && bp < e.end)
  if (exon) return { part: 'exon', start: exon.start, end: exon.end }
  for (const [i, a] of exons.entries()) {
    const b = exons.at(i + 1)
    if (b && bp >= a.end && bp < b.start) return { part: 'intron', start: a.end, end: b.start }
  }
  return undefined
}

/** Types the server's annotation index skips (AnnotationIndex.Skipped): none of them is a gene. */
const SKIPPED_TYPES = new Set([
  'CDS',
  'region',
  'cDNA_match',
  'EST_match',
  'match',
  'match_part',
  'nucleotide_match',
  'protein_match',
  'translated_nucleotide_match',
  'nucleotide_to_protein_match',
  'expressed_sequence_match',
])

/**
 * The "Comment on this …" choices for a right-clicked feature, only for what the server would accept (D37):
 * - gene: a top-level feature that is not CDS, region or an alignment;
 * - transcript: a feature with a parent and at least one exon child (a clicked CDS, UTR or exon has none);
 * - exon and intron: a feature with exon children and a strand of + or - (the server numbers exons by strand).
 * None unless it has a usable GFF id.
 */
export function featureItems(feature: PlainFeature, bp: number | undefined): FeatureItem[] {
  if (typeof feature.id !== 'string' || !PRINTABLE_ASCII.test(feature.id)) return []
  const featureId = feature.id
  const isHost = exonsOf(feature).length > 0
  const stranded = feature.strand === 1 || feature.strand === -1
  const whole = (part: 'gene' | 'transcript'): FeatureItem[] => [
    { label: `Comment on this ${part}`, featureId, part, start: feature.start, end: feature.end },
  ]
  let wholeItem: FeatureItem[] = []
  if (!feature.hasParent) {
    if (typeof feature.type !== 'string' || !SKIPPED_TYPES.has(feature.type)) wholeItem = whole('gene')
  } else if (isHost) {
    wholeItem = whole('transcript')
  }
  const hit = bp !== undefined && isHost && stranded ? partAt(feature, bp) : undefined
  const partItem: FeatureItem[] = hit
    ? [{ label: `Comment on this ${hit.part}`, featureId, part: hit.part, start: hit.start, end: hit.end }]
    : []
  return feature.hasParent ? [...partItem, ...wholeItem] : [...wholeItem, ...partItem]
}
