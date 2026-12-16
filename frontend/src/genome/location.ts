import type { components } from '../api/schema'

type Sequence = components['schemas']['Sequence']

/** Internal form: 0-based, half-open. The 1-based inclusive text form exists only in parseLocation, resolveRange, formatLocation and displayLocation. */
export interface Region {
  refName: string
  start: number
  end: number
}

const DEFAULT_WIDTH = 50_000
// ASCII digits only (no `u` flag, so \d is [0-9]); single commas between digits; never 1e3, 0x10, +5.
const RANGE = /^\s*(\d(?:,?\d)*)\s*(?:\.\.|-)\s*(\d(?:,?\d)*)\s*$/

export function formatLocation(r: Region): string {
  return `${r.refName}:${String(r.start + 1)}..${String(r.end)}`
}

/** Accepts `ref:s..e` or `ref:s-e` (1-based inclusive, commas allowed). The last colon separates the reference name. */
export function parseLocation(text: string): Region | undefined {
  const trimmed = text.trim()
  const colon = trimmed.lastIndexOf(':')
  if (colon <= 0) return undefined
  const match = RANGE.exec(trimmed.slice(colon + 1))
  if (!match) return undefined
  const first = Number(match[1].replaceAll(',', ''))
  const last = Number(match[2].replaceAll(',', ''))
  if (!Number.isSafeInteger(first) || !Number.isSafeInteger(last) || first < 1 || last < first) return undefined
  const refName = trimmed.slice(0, colon).trim()
  if (refName === '') return undefined
  return { refName, start: first - 1, end: last }
}

function findSequence(name: string, seqs: Sequence[]): Sequence | undefined {
  return seqs.find((s) => s.name === name) ?? seqs.find((s) => s.aliases.includes(name))
}

/** Maps a reference name or alias to the canonical name and clamps the end to the sequence length. */
export function resolveLocation(r: Region, seqs: Sequence[]): Region | undefined {
  const seq = findSequence(r.refName, seqs)
  if (!seq || r.start >= seq.length) return undefined
  return { refName: seq.name, start: r.start, end: Math.min(r.end, seq.length) }
}

const POSITION = /^\s*(\d(?:,?\d)*)\s*(?:(?:\.\.|-)\s*(\d(?:,?\d)*)\s*)?$/

export type RangeResult = { region: Region; error?: undefined } | { region?: undefined; error: string }

/**
 * Strict form for typed locations: `ref:s..e`, `ref:s-e` or `ref:s` (one base), 1-based inclusive, commas allowed.
 * Unlike resolveLocation nothing is clamped: an end past the sequence is an error. Aliases give the canonical name.
 */
export function resolveRange(text: string, seqs: Sequence[]): RangeResult {
  const trimmed = text.trim()
  const colon = trimmed.lastIndexOf(':')
  const match = colon > 0 ? POSITION.exec(trimmed.slice(colon + 1)) : null
  const name = trimmed.slice(0, Math.max(colon, 0)).trim()
  if (!match || name === '') return { error: 'Enter a location like NC_000001.1:1,201..1,400.' }
  const first = Number(match[1].replaceAll(',', ''))
  const lastText = match[2] as string | undefined
  const last = lastText === undefined ? first : Number(lastText.replaceAll(',', ''))
  if (!Number.isSafeInteger(first) || !Number.isSafeInteger(last)) {
    return { error: 'Enter a location like NC_000001.1:1,201..1,400.' }
  }
  const seq = findSequence(name, seqs)
  if (!seq) return { error: `There is no sequence named ${name} in this assembly.` }
  if (first < 1) return { error: 'Positions start at 1.' }
  if (last < first) return { error: 'The start must not be after the end.' }
  if (last > seq.length) return { error: `${seq.name} is ${seq.length.toLocaleString('en-US')} bp long.` }
  return { region: { refName: seq.name, start: first - 1, end: last } }
}

/** The first sequence from its start; `seqs` must not be empty. */
export function defaultLocation(seqs: Sequence[]): Region {
  if (seqs.length === 0) throw new Error('An assembly has at least one sequence')
  const first = seqs[0]
  return { refName: first.name, start: 0, end: Math.min(first.length, DEFAULT_WIDTH) }
}

/** The 1-based inclusive text form with thousands separators, for display only (`NC_000001.1:1,201..1,400`). */
export function displayLocation(r: Region): string {
  const grouped = (n: number) => n.toLocaleString('en-US')
  return `${r.refName}:${grouped(r.start + 1)}..${grouped(r.end)}`
}

/** The span plus its own length on each side, at least 1,000 bp in total; the start is clamped at 0, the end is not (navigateTo and resolveLocation clamp it to the sequence). */
export function paddedRegion(r: Region): Region {
  const length = r.end - r.start
  const pad = Math.max(length, Math.ceil((1000 - length) / 2))
  return { refName: r.refName, start: Math.max(0, r.start - pad), end: r.end + pad }
}
