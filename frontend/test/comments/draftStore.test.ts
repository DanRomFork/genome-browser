// @vitest-environment jsdom
import { afterEach, describe, expect, it, vi } from 'vitest'
import { keep, take, type Draft } from '../../src/comments/draftStore'

const KEY = 'gb.comment-draft'
const ACC = 'GCF_000000001.1'

const draft: Draft = {
  accession: ACC,
  target: { kind: 'range', region: { refName: 'NC_000001.1', start: 10, end: 20 } },
  id: '11111111-1111-4111-8111-111111111111',
  body: 'line one\nline <b>two</b>',
  location: 'NC_000001.1:11..20',
}

afterEach(() => {
  vi.restoreAllMocks()
  sessionStorage.clear()
})

describe('draftStore', () => {
  it('keeps a draft and takes it back unchanged', () => {
    keep(draft)
    expect(take(ACC)).toEqual(draft)
  })

  it('round-trips a feature draft with its claim', () => {
    const feature: Draft = {
      ...draft,
      target: {
        kind: 'feature',
        region: { refName: 'NC_000001.1', start: 600, end: 800 },
        claim: { annotationSetId: 'set-1', featureId: 'rna-XM_1', part: 'exon' },
        featureName: 'orxA',
      },
    }
    keep(feature)
    expect(take(ACC)).toEqual(feature)
  })

  it('round-trips a range draft with typed text and no region yet', () => {
    const typed: Draft = { ...draft, target: { kind: 'range' }, location: ' chr1:5..9 ' }
    keep(typed)
    expect(take(ACC)).toEqual(typed)
  })

  it('round-trips an empty location', () => {
    const empty: Draft = { ...draft, target: { kind: 'range' }, location: '' }
    keep(empty)
    expect(take(ACC)).toEqual(empty)
  })

  it('a draft stored before the location field existed is dropped', () => {
    sessionStorage.setItem(KEY, JSON.stringify({ ...draft, location: undefined, savedAt: Date.now() }))
    expect(take(ACC)).toBeUndefined()
  })

  it('take removes the draft: a second take finds nothing', () => {
    keep(draft)
    expect(take(ACC)).toBeDefined()
    expect(take(ACC)).toBeUndefined()
    expect(sessionStorage.getItem(KEY)).toBeNull()
  })

  it('keeps one slot: a later keep replaces the earlier draft', () => {
    keep(draft)
    keep({ ...draft, body: 'newer' })
    expect(take(ACC)?.body).toBe('newer')
  })

  it('returns nothing when nothing was kept', () => {
    expect(take(ACC)).toBeUndefined()
  })

  it('a draft for another assembly is not taken and stays in the slot', () => {
    keep(draft)
    expect(take('GCF_000000002.1')).toBeUndefined()
    expect(sessionStorage.getItem(KEY)).not.toBeNull()
    expect(take(ACC)).toEqual(draft)
  })

  describe('a malformed slot gives nothing and never throws', () => {
    it.each([
      ['not JSON', '{oops'],
      ['null', 'null'],
      ['a number', '42'],
      ['a string', '"x"'],
      ['an array', '[]'],
      ['an empty object', '{}'],
      ['missing body', JSON.stringify({ ...draft, savedAt: Date.now(), body: undefined })],
      ['body not a string', JSON.stringify({ ...draft, savedAt: Date.now(), body: 5 })],
      ['id not a string', JSON.stringify({ ...draft, savedAt: Date.now(), id: 1 })],
      ['accession not a string', JSON.stringify({ ...draft, savedAt: Date.now(), accession: 1 })],
      ['missing target', JSON.stringify({ ...draft, savedAt: Date.now(), target: undefined })],
      ['target null', JSON.stringify({ ...draft, savedAt: Date.now(), target: null })],
      [
        'unknown target kind',
        JSON.stringify({ ...draft, savedAt: Date.now(), target: { kind: 'x', region: draft.target.region } }),
      ],
      [
        'feature without a region',
        JSON.stringify({
          ...draft,
          savedAt: Date.now(),
          target: { kind: 'feature', claim: { annotationSetId: 's', featureId: 'f', part: 'exon' } },
        }),
      ],
      ['range region null', JSON.stringify({ ...draft, savedAt: Date.now(), target: { kind: 'range', region: null } })],
      [
        'range region a string',
        JSON.stringify({ ...draft, savedAt: Date.now(), target: { kind: 'range', region: 'x' } }),
      ],
      ['missing location', JSON.stringify({ ...draft, savedAt: Date.now(), location: undefined })],
      ['location a number', JSON.stringify({ ...draft, savedAt: Date.now(), location: 7 })],
      ['location null', JSON.stringify({ ...draft, savedAt: Date.now(), location: null })],
      [
        'region start a string',
        JSON.stringify({
          ...draft,
          savedAt: Date.now(),
          target: { kind: 'range', region: { refName: 'a', start: '1', end: 2 } },
        }),
      ],
      [
        'region refName missing',
        JSON.stringify({ ...draft, savedAt: Date.now(), target: { kind: 'range', region: { start: 1, end: 2 } } }),
      ],
      ['missing savedAt', JSON.stringify(draft)],
      ['savedAt a string', JSON.stringify({ ...draft, savedAt: 'now' })],
      ...[
        ['start negative', -1, 5],
        ['start equals end', 5, 5],
        ['start after end', 9, 5],
        ['start fractional', 1.5, 5],
        ['end fractional', 1, 5.5],
        ['end beyond safe integer', 1, 2 ** 60],
        ['start null', null, 5],
      ].map(([name, start, end]) => [
        `region ${String(name)}`,
        JSON.stringify({
          ...draft,
          savedAt: Date.now(),
          target: { kind: 'range', region: { refName: 'a', start, end } },
        }),
      ]),
      ...[
        ['no claim', undefined],
        ['claim null', null],
        ['claim without annotationSetId', { featureId: 'f', part: 'exon' }],
        ['claim without featureId', { annotationSetId: 's', part: 'exon' }],
        ['claim featureId a number', { annotationSetId: 's', featureId: 3, part: 'exon' }],
        ['claim part unknown', { annotationSetId: 's', featureId: 'f', part: 'cds' }],
        ['claim part missing', { annotationSetId: 's', featureId: 'f' }],
      ].map(([name, claim]) => [
        `feature ${name as string}`,
        JSON.stringify({
          ...draft,
          savedAt: Date.now(),
          target: { kind: 'feature', region: draft.target.region, claim },
        }),
      ]),
    ])('%s', (_name, raw) => {
      sessionStorage.setItem(KEY, raw)
      expect(take(ACC)).toBeUndefined()
    })
  })

  it('a stored draft for another assembly that is malformed is not an error either', () => {
    sessionStorage.setItem(KEY, JSON.stringify({ accession: 'other' }))
    expect(take(ACC)).toBeUndefined()
  })

  it('keep swallows a storage error (quota, disabled storage)', () => {
    vi.spyOn(Storage.prototype, 'setItem').mockImplementation(() => {
      throw new DOMException('full', 'QuotaExceededError')
    })
    expect(() => {
      keep(draft)
    }).not.toThrow()
  })

  it('take swallows a storage error on read', () => {
    keep(draft)
    vi.spyOn(Storage.prototype, 'getItem').mockImplementation(() => {
      throw new DOMException('denied', 'SecurityError')
    })
    expect(take(ACC)).toBeUndefined()
  })

  it('take does not throw when removing the slot fails', () => {
    keep(draft)
    vi.spyOn(Storage.prototype, 'removeItem').mockImplementation(() => {
      throw new DOMException('denied', 'SecurityError')
    })
    expect(() => take(ACC)).not.toThrow()
  })

  describe('claims and ages', () => {
    const featureDraft = (part: string): Draft =>
      ({
        ...draft,
        target: {
          kind: 'feature',
          region: draft.target.region,
          claim: { annotationSetId: 's', featureId: 'f', part },
        },
      }) as Draft

    it.each(['gene', 'transcript', 'exon', 'intron'])('accepts a %s claim', (part) => {
      keep(featureDraft(part))
      expect(take(ACC)).toEqual(featureDraft(part))
    })

    it('accepts a single-base region (start + 1 = end) and start 0', () => {
      const d: Draft = { ...draft, target: { kind: 'range', region: { refName: 'a', start: 0, end: 1 } } }
      keep(d)
      expect(take(ACC)).toEqual(d)
    })

    it('stores a savedAt timestamp', () => {
      vi.useFakeTimers()
      vi.setSystemTime(new Date('2026-12-16T10:00:00Z'))
      keep(draft)
      const stored = JSON.parse(sessionStorage.getItem(KEY) ?? '{}') as { savedAt?: number }
      expect(stored.savedAt).toBe(Date.parse('2026-12-16T10:00:00Z'))
      vi.useRealTimers()
    })

    describe('age limit of one hour', () => {
      afterEach(() => {
        vi.useRealTimers()
      })
      const at = (offsetMs: number) => {
        vi.useFakeTimers()
        vi.setSystemTime(new Date('2026-12-16T10:00:00Z'))
        keep(draft)
        vi.setSystemTime(new Date('2026-12-16T10:00:00Z').getTime() + offsetMs)
      }

      it('takes a draft kept 59 minutes ago', () => {
        at(59 * 60_000)
        expect(take(ACC)).toEqual(draft)
      })

      it('takes a draft kept exactly one hour ago', () => {
        at(60 * 60_000)
        expect(take(ACC)).toEqual(draft)
      })

      it('ignores and removes a draft older than one hour', () => {
        at(60 * 60_000 + 1)
        expect(take(ACC)).toBeUndefined()
        expect(sessionStorage.getItem(KEY)).toBeNull()
      })

      it('removes a stale draft of another assembly too', () => {
        at(2 * 60 * 60_000)
        expect(take('GCF_000000002.1')).toBeUndefined()
        expect(sessionStorage.getItem(KEY)).toBeNull()
      })

      it('removes a malformed slot', () => {
        sessionStorage.setItem(KEY, '{nope')
        expect(take(ACC)).toBeUndefined()
        expect(sessionStorage.getItem(KEY)).toBeNull()
      })

      it('leaves a fresh draft of another assembly in the slot', () => {
        at(60_000)
        expect(take('GCF_000000002.1')).toBeUndefined()
        expect(take(ACC)).toEqual(draft)
      })
    })
  })
})
