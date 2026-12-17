import { describe, expect, it } from 'vitest'
import type { components } from '../../src/api/schema'
import {
  defaultLocation,
  displayLocation,
  displayPosition,
  formatLocation,
  paddedRegion,
  parseLocation,
  resolveLocation,
  resolveFields,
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

describe('displayPosition', () => {
  it.each([
    [1, '1'],
    [999, '999'],
    [1000, '1,000'],
    [1_234_567, '1,234,567'],
    [123_456_789, '123,456,789'],
  ])('%d is %s', (n, text) => {
    expect(displayPosition(n)).toBe(text)
  })
})

describe('resolveFields', () => {
  const seqs: Sequence[] = [
    { name: 'NC_000001.1', length: 5000, aliases: ['1', 'chr1'] },
    { name: 'NC_000002.1', length: 12_345, aliases: ['2'] },
  ]
  const WHOLE = 'Enter a whole number, like 1,201.'
  const S1 = 'NC_000001.1'

  describe('accepted values give 0-based half-open regions', () => {
    it.each([
      ['plain numbers', S1, '1201', '1400', { refName: S1, start: 1200, end: 1400 }],
      ['commas', S1, '1,201', '1,400', { refName: S1, start: 1200, end: 1400 }],
      ['one base (start = end)', S1, '5', '5', { refName: S1, start: 4, end: 5 }],
      ['one base with commas', 'NC_000002.1', '1,234', '1,234', { refName: 'NC_000002.1', start: 1233, end: 1234 }],
      ['the first base', S1, '1', '1', { refName: S1, start: 0, end: 1 }],
      ['the whole sequence', S1, '1', '5000', { refName: S1, start: 0, end: 5000 }],
      [
        'end equal to the length',
        'NC_000002.1',
        '12,000',
        '12,345',
        { refName: 'NC_000002.1', start: 11_999, end: 12_345 },
      ],
      ['the last base', S1, '5000', '5000', { refName: S1, start: 4999, end: 5000 }],
      ['surrounding whitespace', S1, '  10\n', ' 20 ', { refName: S1, start: 9, end: 20 }],
      ['leading zeros', S1, '007', '010', { refName: S1, start: 6, end: 10 }],
    ])('%s', (_name, sequence, start, end, region) => {
      expect(resolveFields(sequence, start, end, seqs)).toEqual({ region })
    })
  })

  describe('aliases give the canonical name', () => {
    it.each([
      ['1', S1],
      ['chr1', S1],
      ['2', 'NC_000002.1'],
    ])('%s', (alias, name) => {
      expect(resolveFields(alias, '5', '10', seqs).region?.refName).toBe(name)
    })

    it('a canonical name wins over another sequence alias of the same text', () => {
      const clash: Sequence[] = [
        { name: 'a', length: 100, aliases: ['b'] },
        { name: 'b', length: 100, aliases: [] },
      ]
      expect(resolveFields('b', '1', '2', clash).region?.refName).toBe('b')
    })

    it('the length message names the canonical sequence, not the alias', () => {
      expect(resolveFields('chr1', '1', '5001', seqs)).toEqual({ problems: { end: 'NC_000001.1 is 5,000 bp long.' } })
    })
  })

  describe('sequence problems', () => {
    it('an empty sequence asks to choose one', () => {
      expect(resolveFields('', '1', '10', seqs)).toEqual({ problems: { sequence: 'Choose a sequence.' } })
    })

    it('an unknown sequence names what was typed', () => {
      expect(resolveFields('chrZ', '1', '10', seqs)).toEqual({
        problems: { sequence: 'There is no sequence named chrZ in this assembly.' },
      })
    })

    it('the name is matched exactly (case matters)', () => {
      expect(resolveFields('nc_000001.1', '1', '10', seqs).problems?.sequence).toBe(
        'There is no sequence named nc_000001.1 in this assembly.',
      )
    })

    it('no sequences at all: the name is unknown', () => {
      expect(resolveFields(S1, '1', '2', [])).toEqual({
        problems: { sequence: 'There is no sequence named NC_000001.1 in this assembly.' },
      })
    })

    it('a sequence name containing colons is just a name', () => {
      const odd: Sequence[] = [{ name: 'HLA-A*01:01:01:01', length: 100, aliases: [] }]
      expect(resolveFields('HLA-A*01:01:01:01', '5', '9', odd)).toEqual({
        region: { refName: 'HLA-A*01:01:01:01', start: 4, end: 9 },
      })
    })

    it('a sequence problem comes together with the problems of the positions', () => {
      expect(resolveFields('', '', 'x', seqs)).toEqual({
        problems: { sequence: 'Choose a sequence.', start: WHOLE, end: WHOLE },
      })
    })
  })

  describe('position problems', () => {
    it.each([
      ['empty', ''],
      ['blank', '   '],
      ['letters', 'abc'],
      ['an exponent', '1e3'],
      ['hexadecimal', '0x10'],
      ['a plus sign', '+5'],
      ['a negative number', '-1'],
      ['a decimal', '1.5'],
      ['a leading comma', ',1'],
      ['a trailing comma', '1,'],
      ['a doubled comma', '1,,000'],
      ['an underscore number', '1_000'],
      ['a space inside a number', '1 000'],
      ['a range in one field', '1..10'],
    ])('%s is not a whole number (start and end alike)', (_name, text) => {
      expect(resolveFields(S1, text, '10', seqs)).toEqual({ problems: { start: WHOLE } })
      expect(resolveFields(S1, '1', text, seqs)).toEqual({ problems: { end: WHOLE } })
    })

    it('a number too large to be exact is not a whole number', () => {
      expect(resolveFields(S1, '1', '99999999999999999999', seqs)).toEqual({ problems: { end: WHOLE } })
    })

    it('0 says positions start at 1, on the field that has it', () => {
      expect(resolveFields(S1, '0', '10', seqs)).toEqual({ problems: { start: 'Positions start at 1.' } })
      expect(resolveFields(S1, '1', '0', seqs).problems?.end).toBe('Positions start at 1.')
      expect(resolveFields(S1, '0', '0', seqs)).toEqual({
        problems: { start: 'Positions start at 1.', end: 'Positions start at 1.' },
      })
    })

    it('start after end is reported on the start', () => {
      expect(resolveFields(S1, '20', '10', seqs)).toEqual({
        problems: { start: 'The start must not be after the end.' },
      })
    })

    it('an end past the length states the length with thousands separators', () => {
      expect(resolveFields(S1, '1', '5001', seqs)).toEqual({ problems: { end: 'NC_000001.1 is 5,000 bp long.' } })
      expect(resolveFields('NC_000002.1', '1', '999999', seqs)).toEqual({
        problems: { end: 'NC_000002.1 is 12,345 bp long.' },
      })
    })

    it('a start past the length is reported on the start too (nothing is clamped)', () => {
      expect(resolveFields(S1, '6000', '7000', seqs)).toEqual({
        problems: { start: 'NC_000001.1 is 5,000 bp long.', end: 'NC_000001.1 is 5,000 bp long.' },
      })
    })

    it('start past the end of the order check: order before length on the start, length on the end', () => {
      expect(resolveFields(S1, '9000', '8000', seqs)).toEqual({
        problems: { start: 'The start must not be after the end.', end: 'NC_000001.1 is 5,000 bp long.' },
      })
    })

    it('an unreadable start leaves the end checked on its own', () => {
      expect(resolveFields(S1, 'x', '5001', seqs)).toEqual({
        problems: { start: WHOLE, end: 'NC_000001.1 is 5,000 bp long.' },
      })
    })

    it('a result has a region or problems, never both, and problems are never empty', () => {
      const ok = resolveFields('1', '1', '2', seqs)
      expect(ok.problems).toBeUndefined()
      const bad = resolveFields('x', '1', '2', seqs)
      expect(bad.region).toBeUndefined()
      expect(Object.keys(bad.problems ?? {}).length).toBeGreaterThan(0)
    })
  })

  it('displayLocation and displayPosition round-trip through resolveFields', () => {
    const regions: Region[] = [
      { refName: S1, start: 0, end: 1 },
      { refName: S1, start: 1200, end: 1400 },
      { refName: 'NC_000002.1', start: 11_999, end: 12_345 },
      { refName: S1, start: 0, end: 5000 },
    ]
    for (const region of regions) {
      const result = resolveFields(region.refName, displayPosition(region.start + 1), displayPosition(region.end), seqs)
      expect(result).toEqual({ region })
    }
  })
})
