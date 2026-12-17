import type { DraftTarget } from './bridge'

/**
 * A comment being written. `id` is the client-generated thread id, re-sent while the content is unchanged.
 * `sequence`, `start` and `end` are the typed fields of a range draft (1-based inclusive text; all '' while empty,
 * and for a feature draft, whose region is locked).
 */
export interface Draft {
  accession: string
  target: DraftTarget
  id: string
  body: string
  sequence: string
  start: string
  end: string
}

// Drafts kept before the three fields existed hold one `ref:start..end` text.
function splitLocation(location: string): { sequence: string; start: string; end: string } {
  const colon = location.lastIndexOf(':')
  if (colon <= 0) return { sequence: '', start: '', end: '' }
  const sequence = location.slice(0, colon).trim()
  const parts = location.slice(colon + 1).split(/\.\.|-/)
  // More than one separator was never a valid location: keep the sequence, leave the positions to retype.
  if (parts.length > 2) return { sequence, start: '', end: '' }
  const [start = '', end = start] = parts
  return { sequence, start: start.trim(), end: end.trim() }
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

/** Forgets every kept slot: after a real sign-out, so the next person in this tab does not see the text. */
export function clearDrafts(): void {
  try {
    sessionStorage.removeItem(KEY)
    sessionStorage.removeItem(REPLY_KEY)
    sessionStorage.removeItem(EDIT_KEY)
  } catch {
    // Storage is unavailable: nothing was kept.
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
  const {
    accession,
    target,
    id,
    body,
    location,
    sequence,
    start: typedStart,
    end: typedEnd,
    savedAt,
  } = value as Record<string, unknown>
  if (typeof savedAt !== 'number') return undefined
  if (typeof accession !== 'string' || typeof id !== 'string' || typeof body !== 'string') return undefined
  let fields: { sequence: string; start: string; end: string }
  if (typeof sequence === 'string' && typeof typedStart === 'string' && typeof typedEnd === 'string') {
    fields = { sequence, start: typedStart, end: typedEnd }
  } else if (typeof location === 'string') {
    fields = splitLocation(location)
  } else {
    return undefined
  }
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
  return { draft: { accession, target: target as DraftTarget, id, body, ...fields }, savedAt }
}

/** A reply being written; `id` is the client-generated comment id, re-sent while the text is unchanged. */
export interface ReplyDraft {
  accession: string
  threadId: string
  id: string
  body: string
}

const REPLY_KEY = 'gb.reply-draft'

/** Keeps a reply across the sign-in that a 401 forces (one slot, this tab only). Storage errors are ignored. */
export function keepReply(reply: ReplyDraft): void {
  try {
    sessionStorage.setItem(REPLY_KEY, JSON.stringify({ ...reply, savedAt: Date.now() }))
  } catch {
    // Storage is unavailable or full: the text is lost, nothing else breaks.
  }
}

/** The kept reply for this thread, removed from the store; undefined if none, stale or for another thread. */
export function takeReply(accession: string, threadId: string): ReplyDraft | undefined {
  try {
    const raw = sessionStorage.getItem(REPLY_KEY)
    if (raw === null) return undefined
    let value: unknown
    try {
      value = JSON.parse(raw)
    } catch {
      sessionStorage.removeItem(REPLY_KEY)
      return undefined
    }
    if (typeof value !== 'object' || value === null) {
      sessionStorage.removeItem(REPLY_KEY)
      return undefined
    }
    const kept = value as Record<string, unknown>
    if (
      typeof kept.accession !== 'string' ||
      typeof kept.threadId !== 'string' ||
      typeof kept.id !== 'string' ||
      typeof kept.body !== 'string' ||
      typeof kept.savedAt !== 'number' ||
      Date.now() - kept.savedAt > MAX_AGE_MS
    ) {
      sessionStorage.removeItem(REPLY_KEY)
      return undefined
    }
    if (kept.accession !== accession || kept.threadId !== threadId) return undefined
    sessionStorage.removeItem(REPLY_KEY)
    return { accession: kept.accession, threadId: kept.threadId, id: kept.id, body: kept.body }
  } catch {
    return undefined
  }
}

/** An edit being made; `baseRevision` is the revision the text started from. */
export interface EditDraft {
  accession: string
  threadId: string
  commentId: string
  baseRevision: number
  body: string
}

const EDIT_KEY = 'gb.edit-draft'

/** Keeps an edit across the sign-in that a 401 forces (one slot, this tab only). Storage errors are ignored. */
export function keepEdit(edit: EditDraft): void {
  try {
    sessionStorage.setItem(EDIT_KEY, JSON.stringify({ ...edit, savedAt: Date.now() }))
  } catch {
    // Storage is unavailable or full: the text is lost, nothing else breaks.
  }
}

/** The kept edit for this thread, removed from the store; undefined if none, stale or for another thread. */
export function takeEdit(accession: string, threadId: string): EditDraft | undefined {
  try {
    const raw = sessionStorage.getItem(EDIT_KEY)
    if (raw === null) return undefined
    let value: unknown
    try {
      value = JSON.parse(raw)
    } catch {
      sessionStorage.removeItem(EDIT_KEY)
      return undefined
    }
    if (typeof value !== 'object' || value === null) {
      sessionStorage.removeItem(EDIT_KEY)
      return undefined
    }
    const kept = value as Record<string, unknown>
    if (
      typeof kept.accession !== 'string' ||
      typeof kept.threadId !== 'string' ||
      typeof kept.commentId !== 'string' ||
      typeof kept.body !== 'string' ||
      typeof kept.baseRevision !== 'number' ||
      !Number.isSafeInteger(kept.baseRevision) ||
      kept.baseRevision < 1 ||
      typeof kept.savedAt !== 'number' ||
      Date.now() - kept.savedAt > MAX_AGE_MS
    ) {
      sessionStorage.removeItem(EDIT_KEY)
      return undefined
    }
    if (kept.accession !== accession || kept.threadId !== threadId) return undefined
    sessionStorage.removeItem(EDIT_KEY)
    return {
      accession: kept.accession,
      threadId: kept.threadId,
      commentId: kept.commentId,
      baseRevision: kept.baseRevision,
      body: kept.body,
    }
  } catch {
    return undefined
  }
}
