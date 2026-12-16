import type { DraftTarget } from './bridge'

/**
 * A comment being written. `id` is the client-generated thread id, re-sent while the content is unchanged.
 * `location` is the typed 1-based text of a range draft ('' while empty, and for a feature draft, whose region is locked).
 */
export interface Draft {
  accession: string
  target: DraftTarget
  id: string
  body: string
  location: string
}

const KEY = 'gb.comment-draft'
const MAX_AGE_MS = 60 * 60 * 1000
const PARTS = ['gene', 'transcript', 'exon', 'intron']

/** Keeps the draft across a sign-in round trip (one slot, this tab only). Storage errors are ignored. */
export function keep(draft: Draft): void {
  try {
    sessionStorage.setItem(KEY, JSON.stringify({ ...draft, savedAt: Date.now() }))
  } catch {
    // Storage is unavailable or full: the draft is lost, nothing else breaks.
  }
}

/** The kept draft for this assembly, removed from the store; undefined if none or it is for another assembly. */
export function take(accession: string): Draft | undefined {
  try {
    const raw = sessionStorage.getItem(KEY)
    if (raw === null) return undefined
    const kept = parse(raw)
    if (kept === undefined || Date.now() - kept.savedAt > MAX_AGE_MS) {
      sessionStorage.removeItem(KEY)
      return undefined
    }
    if (kept.draft.accession !== accession) return undefined
    sessionStorage.removeItem(KEY)
    return kept.draft
  } catch {
    return undefined
  }
}

function parse(raw: string): { draft: Draft; savedAt: number } | undefined {
  let value: unknown
  try {
    value = JSON.parse(raw)
  } catch {
    return undefined
  }
  if (typeof value !== 'object' || value === null) return undefined
  const { accession, target, id, body, location, savedAt } = value as Record<string, unknown>
  if (typeof savedAt !== 'number') return undefined
  if (typeof accession !== 'string' || typeof id !== 'string' || typeof body !== 'string') return undefined
  if (typeof location !== 'string') return undefined
  if (typeof target !== 'object' || target === null) return undefined
  const { kind, region, claim } = target as Record<string, unknown>
  if (kind !== 'range' && kind !== 'feature') return undefined
  // A range draft may have no region yet; a feature draft always has one.
  if (kind === 'feature' || region !== undefined) {
    if (typeof region !== 'object' || region === null) return undefined
    const { refName, start, end } = region as Record<string, unknown>
    if (typeof refName !== 'string' || !Number.isSafeInteger(start) || !Number.isSafeInteger(end)) return undefined
    // 0-based, half-open: a single base is start + 1 = end, so start < end always holds.
    if ((start as number) < 0 || (start as number) >= (end as number)) return undefined
  }
  if (kind === 'feature') {
    if (typeof claim !== 'object' || claim === null) return undefined
    const { annotationSetId, featureId, part } = claim as Record<string, unknown>
    if (typeof annotationSetId !== 'string' || typeof featureId !== 'string') return undefined
    if (typeof part !== 'string' || !PARTS.includes(part)) return undefined
  }
  return { draft: { accession, target: target as DraftTarget, id, body, location }, savedAt }
}
