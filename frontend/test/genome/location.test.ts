import { describe, expect, it } from 'vitest'
import type { components } from '../../src/api/schema'
import {
  defaultLocation,
  displayLocation,
  formatLocation,
  paddedRegion,
  parseLocation,
  resolveLocation,
  type Region,
} from '../../src/genome/location'

type Sequence = components['schemas']['Sequence']

describe('parseLocation', () => {
  const valid: [string, string, Region][] = [
    ['dots', 'chr1:1..100', { refName: 'chr1', start: 0, end: 100 }],
    ['dash', 'chr1:1-100', { refName: 'chr1', start: 0, end: 100 }],
    ['commas', 'chr1:1,001..2,000,000', { refName: 'chr1', start: 1000, end: 2_000_000 }],
    ['spaces', ' chr1: 5 .. 10 ', { refName: 'chr1', start: 4, end: 10 }],
    ['space before colon', 'chr1 :5..10', { refName: 'chr1', start: 4, end: 10 }],
    ['single base', 'chr1:5..5', { refName: 'chr1', start: 4, end: 5 }],
    ['first base', 'chr1:1..1', { refName: 'chr1', start: 0, end: 1 }],
    ['last colon splits', 'chr1:alt:5..10', { refName: 'chr1:alt', start: 4, end: 10 }],
    ['several colons', 'a:b:c:7-9', { refName: 'a:b:c', start: 6, end: 9 }],
  ]
  it.each(valid)('parses %s', (_name, text, expected) => {
    expect(parseLocation(text)).toEqual(expected)
  })

  const invalid: [string, string][] = [
    ['start below 1', 'chr1:0..10'],
    ['end before start', 'chr1:10..9'],
    ['ref only with colon', 'chr1:'],
    ['no colon', 'chr1'],
    ['empty string', ''],
    ['empty ref', ':1..10'],
    ['blank ref', '  :5..10'],
    ['non-integer start', 'chr1:a..10'],
    ['decimal', 'chr1:1.5..10'],
    ['negative', 'chr1:-5..10'],
    ['single number', 'chr1:5'],
    ['missing end', 'chr1:5..'],
    ['trailing junk', 'chr1:5..10x'],
    ['double comma', 'chr1:1,,2..5'],
    ['trailing comma', 'chr1:1,..5'],
    ['leading comma', 'chr1:,1..5'],
    ['exponent', 'chr1:1e3..2e3'],
    ['hex', 'chr1:0x10..0x20'],
    ['plus sign', 'chr1:+5..10'],
    ['Arabic-Indic digits', 'chr1:١..٢'],
    ['unsafe integer', 'chr1:1..99999999999999999999'],
  ]
  it.each(invalid)('rejects %s', (_name, text) => {
    expect(parseLocation(text)).toBeUndefined()
  })
})

describe('formatLocation', () => {
  it('is 1-based inclusive without commas', () => {
    expect(formatLocation({ refName: 'chr1', start: 0, end: 50_000 })).toBe('chr1:1..50000')
    expect(formatLocation({ refName: 'chr1', start: 4, end: 5 })).toBe('chr1:5..5')
  })

  it('round-trips through parseLocation, including refs with colons', () => {
    const refs = ['chr1', 'NC_051861.1', 'a:b', 'x-y', '1']
    let n = 0
    for (const refName of refs) {
      for (let start = 0; start < 5_000_000; start = start * 3 + 7) {
        for (const width of [1, 2, 999, 123_456]) {
          const region = { refName, start, end: start + width }
          expect(parseLocation(formatLocation(region))).toEqual(region)
          n++
        }
      }
    }
    expect(n).toBeGreaterThan(100)
  })
})

describe('resolveLocation', () => {
  const seqs: Sequence[] = [
    { name: 'NC_000001.1', length: 1000, aliases: ['1', 'CM000001.1'] },
    { name: 'NC_000002.1', length: 500, aliases: ['2'] },
  ]

  it('keeps a canonical name', () => {
    expect(resolveLocation({ refName: 'NC_000002.1', start: 10, end: 20 }, seqs)).toEqual({
      refName: 'NC_000002.1',
      start: 10,
      end: 20,
    })
  })

  it('maps an alias to the canonical name', () => {
    expect(resolveLocation({ refName: 'CM000001.1', start: 0, end: 10 }, seqs)).toEqual({
      refName: 'NC_000001.1',
      start: 0,
      end: 10,
    })
    expect(resolveLocation({ refName: '2', start: 0, end: 10 }, seqs)?.refName).toBe('NC_000002.1')
  })

  it('prefers a name over another sequence alias', () => {
    const tricky: Sequence[] = [
      { name: 'A', length: 100, aliases: ['B'] },
      { name: 'B', length: 200, aliases: [] },
    ]
    expect(resolveLocation({ refName: 'B', start: 0, end: 10 }, tricky)?.refName).toBe('B')
  })

  it('clamps the end to the sequence length', () => {
    expect(resolveLocation({ refName: '2', start: 100, end: 99_999 }, seqs)?.end).toBe(500)
  })

  it('accepts the last base and rejects start at or past the length', () => {
    expect(resolveLocation({ refName: '2', start: 499, end: 500 }, seqs)).toEqual({
      refName: 'NC_000002.1',
      start: 499,
      end: 500,
    })
    expect(resolveLocation({ refName: '2', start: 500, end: 501 }, seqs)).toBeUndefined()
    expect(resolveLocation({ refName: '2', start: 9999, end: 10_000 }, seqs)).toBeUndefined()
  })

  it('returns undefined for an unknown reference', () => {
    expect(resolveLocation({ refName: 'nope', start: 0, end: 1 }, seqs)).toBeUndefined()
    expect(resolveLocation({ refName: 'nc_000001.1', start: 0, end: 1 }, seqs)).toBeUndefined()
  })
})

describe('defaultLocation', () => {
  it('covers a short first sequence entirely', () => {
    expect(defaultLocation([{ name: 's', length: 1234, aliases: [] }])).toEqual({
      refName: 's',
      start: 0,
      end: 1234,
    })
  })

  it('caps a long first sequence at 50,000 bases', () => {
    expect(
      defaultLocation([
        { name: 'big', length: 172_694_488, aliases: [] },
        { name: 'small', length: 10, aliases: [] },
      ]),
    ).toEqual({ refName: 'big', start: 0, end: 50_000 })
  })

  it('uses the exact length at the cap', () => {
    expect(defaultLocation([{ name: 's', length: 50_000, aliases: [] }]).end).toBe(50_000)
  })

  it('throws on an empty list', () => {
    expect(() => defaultLocation([])).toThrow()
  })
})

describe('displayLocation', () => {
  it('is 1-based inclusive with thousands separators', () => {
    expect(displayLocation({ refName: 'NC_000001.1', start: 1200, end: 1400 })).toBe('NC_000001.1:1,201..1,400')
  })

  it.each([
    [{ refName: 's', start: 0, end: 1 }, 's:1..1'],
    [{ refName: 's', start: 0, end: 999 }, 's:1..999'],
    [{ refName: 's', start: 999, end: 1000 }, 's:1,000..1,000'],
    [{ refName: 's', start: 999_999, end: 1_000_000 }, 's:1,000,000..1,000,000'],
    [{ refName: 'a:b', start: 4, end: 9 }, 'a:b:5..9'],
  ])('%j', (region, text) => {
    expect(displayLocation(region)).toBe(text)
  })
})

describe('paddedRegion', () => {
  const r = (start: number, end: number) => ({ refName: 'NC_000001.1', start, end })

  it('pads by the span length on each side when that gives at least 1,000 bp in total', () => {
    expect(paddedRegion(r(2000, 2400))).toEqual(r(1600, 2800))
    expect(paddedRegion(r(5000, 6000))).toEqual(r(4000, 7000))
  })

  it('a 1 bp span becomes at least 1,000 bp in total', () => {
    const p = paddedRegion(r(5000, 5001))
    expect(p.end - p.start).toBeGreaterThanOrEqual(1000)
    expect(p.start).toBeLessThan(5000)
    expect(p.end).toBeGreaterThan(5001)
    // symmetric around the span
    expect(5000 - p.start).toBe(p.end - 5001)
  })

  it('short spans are padded up to 1,000 bp in total', () => {
    for (const length of [1, 2, 10, 100, 499, 500]) {
      const p = paddedRegion(r(10_000, 10_000 + length))
      expect(p.end - p.start).toBeGreaterThanOrEqual(1000)
      expect(p.start).toBeLessThanOrEqual(10_000)
      expect(p.end).toBeGreaterThanOrEqual(10_000 + length)
    }
  })

  it('the start is clamped at 0 and never negative', () => {
    expect(paddedRegion(r(0, 100)).start).toBe(0)
    expect(paddedRegion(r(10, 20)).start).toBe(0)
    expect(paddedRegion(r(300, 400)).start).toBeGreaterThanOrEqual(0)
  })

  it('keeps the refName and always contains the span', () => {
    for (const [s, e] of [
      [0, 1],
      [0, 50_000],
      [123, 124],
      [999_000, 1_000_000],
    ] as const) {
      const p = paddedRegion(r(s, e))
      expect(p.refName).toBe('NC_000001.1')
      expect(p.start).toBeLessThanOrEqual(s)
      expect(p.end).toBeGreaterThanOrEqual(e)
    }
  })

  it('a whole-sequence span still grows (the end is not clamped here, resolveLocation clamps it)', () => {
    expect(paddedRegion(r(0, 5000)).end).toBe(10_000)
  })

  it('its end can run past the sequence end; resolveLocation clamps it for the page', () => {
    const seqs: Sequence[] = [{ name: 'NC_000001.1', length: 5000, aliases: [] }]
    const padded = paddedRegion(r(4900, 5000))
    expect(padded.end).toBeGreaterThan(5000)
    const resolved = resolveLocation(padded, seqs)
    expect(resolved).toEqual({ refName: 'NC_000001.1', start: padded.start, end: 5000 })
  })
})
