import type { components } from '../api/schema'

type Sequence = components['schemas']['Sequence']

/** Internal form: 0-based, half-open. The 1-based inclusive text form exists only in parseLocation, resolveFields, formatLocation, displayLocation and displayPosition. */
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

/** The sequence with this name, else the first with it as an alias: a canonical name wins over another's alias. */
export function findSequence(name: string, seqs: Sequence[]): Sequence | undefined {
  return seqs.find((s) => s.name === name) ?? seqs.find((s) => s.aliases.includes(name))
}

/** Maps a reference name or alias to the canonical name and clamps the end to the sequence length. */
export function resolveLocation(r: Region, seqs: Sequence[]): Region | undefined {
  const seq = findSequence(r.refName, seqs)
  if (!seq || r.start >= seq.length) return undefined
  return { refName: seq.name, start: r.start, end: Math.min(r.end, seq.length) }
}

const WHOLE_NUMBER = /^\s*(\d(?:,?\d)*)\s*$/

export type FieldName = 'sequence' | 'start' | 'end'
export type FieldsResult =
  { region: Region; problems?: undefined } | { region?: undefined; problems: Partial<Record<FieldName, string>> }

/**
 * The three typed fields of a range: a sequence name and 1-based inclusive start and end (commas allowed;
 * start = end is one base). Nothing is clamped. Each problem belongs to one field; an empty `problems` never occurs.
 */
export function resolveFields(sequence: string, start: string, end: string, seqs: Sequence[]): FieldsResult {
  const problems: Partial<Record<FieldName, string>> = {}
  const seq = sequence === '' ? undefined : findSequence(sequence, seqs)
  if (sequence === '') problems.sequence = 'Choose a sequence.'
  else if (!seq) problems.sequence = `There is no sequence named ${sequence} in this assembly.`
  const number = (text: string, name: 'start' | 'end'): number | undefined => {
    const match = WHOLE_NUMBER.exec(text)
    const value = match ? Number(match[1].replaceAll(',', '')) : NaN
    if (!Number.isSafeInteger(value)) {
      problems[name] = 'Enter a whole number, like 1,201.'
      return undefined
    }
    if (value < 1) {
      problems[name] = 'Positions start at 1.'
      return undefined
    }
    return value
  }
  const first = number(start, 'start')
  const last = number(end, 'end')
  if (first !== undefined && last !== undefined && last < first) problems.start = 'The start must not be after the end.'
  if (seq && last !== undefined && last > seq.length && problems.end === undefined) {
    problems.end = `${seq.name} is ${seq.length.toLocaleString('en-US')} bp long.`
  }
  if (seq && first !== undefined && first > seq.length && problems.start === undefined) {
    problems.start = `${seq.name} is ${seq.length.toLocaleString('en-US')} bp long.`
  }
  if (Object.keys(problems).length > 0 || !seq || first === undefined || last === undefined) return { problems }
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
  return `${r.refName}:${displayPosition(r.start + 1)}..${displayPosition(r.end)}`
}

/** A 1-based position with thousands separators, for display and the Start and End fields. */
export function displayPosition(n: number): string {
  return n.toLocaleString('en-US')
}

/** The span plus its own length on each side, at least 1,000 bp in total; the start is clamped at 0, the end is not (navigateTo and resolveLocation clamp it to the sequence). */
export function paddedRegion(r: Region): Region {
  const length = r.end - r.start
  const pad = Math.max(length, Math.ceil((1000 - length) / 2))
  return { refName: r.refName, start: Math.max(0, r.start - pad), end: r.end + pad }
}
