import { describe, expect, it } from 'vitest'
import type { Markers, ThreadSummary } from '../../src/api/comments'
import type { MarkerFeature } from '../../src/comments/bridge'
import {
  SUMMARY_CACHE_LIMIT,
  isThreadId,
  SummaryCache,
  markerCountText,
  markerFeatures,
  markerId,
  parseMarkerId,
} from '../../src/comments/markers'

const region = { refName: 'NC_000001.1', start: 0, end: 5000 }

function uuid(n: number): string {
  return `00000000-0000-4000-8000-${n.toString(16).padStart(12, '0')}`
}

function summary(n: number, over: Partial<ThreadSummary> = {}): ThreadSummary {
  return {
    id: uuid(n),
    sequence: 'NC_000001.1',
    start: n * 10,
    end: n * 10 + 5,
    comment_count: 1,
    created_at: '2026-12-06T10:00:00Z',
    last_activity_at: '2026-12-06T10:00:00Z',
    preview: `preview ${String(n)}`,
    author: { display_name: `Author ${String(n)}`, deleted: false },
    ...over,
  }
}

const THREAD_KEYS = ['commentCount', 'end', 'kind', 'refName', 'start', 'threadId', 'uniqueId']
const THREAD_KEYS_WITH_LABEL = [...THREAD_KEYS, 'label'].sort()
const BIN_KEYS = ['count', 'end', 'kind', 'refName', 'start', 'uniqueId']

describe('markerFeatures: threads', () => {
  const hostile = summary(1, {
    preview: '<script>alert(1)</script> https://x.example/steal [md](javascript:alert(2)) **bold**',
    author: { display_name: '<img src=x onerror=alert(3)>', deleted: false },
    feature_label: 'exon 1 of transcript XM_900001.1 (gene orxA)',
  })
  const plain = summary(2, { comment_count: 3 })
  const markers: Markers = { threads: [hostile, plain], bins: [] }

  it('one feature per thread, in the server order, with the declared fields', () => {
    const features = markerFeatures(markers, region)
    expect(features).toHaveLength(2)
    expect(features[0]).toEqual({
      kind: 'thread',
      uniqueId: `thread:${uuid(1)}`,
      threadId: uuid(1),
      refName: 'NC_000001.1',
      start: 10,
      end: 15,
      label: 'exon 1 of transcript XM_900001.1 (gene orxA)',
      commentCount: 1,
    })
    expect(features[1]).toEqual({
      kind: 'thread',
      uniqueId: `thread:${uuid(2)}`,
      threadId: uuid(2),
      refName: 'NC_000001.1',
      start: 20,
      end: 25,
      commentCount: 3,
    })
  })

  it('has exactly the declared keys: label only when the server sent feature_label', () => {
    const [withLabel, without] = markerFeatures(markers, region)
    expect(Object.keys(withLabel).sort()).toEqual(THREAD_KEYS_WITH_LABEL)
    expect(Object.keys(without).sort()).toEqual(THREAD_KEYS)
    expect('label' in without).toBe(false)
  })

  it('no user text enters a feature: no preview, author or body anywhere, keys or values', () => {
    const text = JSON.stringify(markerFeatures(markers, region))
    for (const leaked of [
      '<script>',
      'alert(1)',
      'https://x.example',
      'javascript:',
      '**bold**',
      '<img',
      'onerror',
      'preview 2',
      'Author 2',
      'display_name',
      'author',
      'preview',
      'body',
    ]) {
      expect(text).not.toContain(leaked)
    }
  })

  it('does not carry created_at, last_activity_at or the server sequence either', () => {
    const text = JSON.stringify(markerFeatures(markers, region))
    expect(text).not.toContain('created_at')
    expect(text).not.toContain('last_activity_at')
    expect(text).not.toContain('"sequence"')
  })

  it('an empty feature_label is passed as it is (it is the server that omits it)', () => {
    const [f] = markerFeatures({ threads: [summary(1, { feature_label: '' })], bins: [] }, region)
    expect('label' in f).toBe(true)
  })

  it('uses the requested region refName, so an alias request keeps the name JBrowse asked for', () => {
    const features = markerFeatures(
      { threads: [summary(1, { sequence: 'NC_000001.1' })], bins: [] },
      {
        refName: 'chr1',
        start: 0,
        end: 100,
      },
    )
    expect(features[0]).toMatchObject({ refName: 'chr1' })
  })

  it('passes 0-based half-open coordinates straight through, large ones too', () => {
    const [f] = markerFeatures({ threads: [summary(1, { start: 0, end: 1 })], bins: [] }, region)
    expect(f).toMatchObject({ start: 0, end: 1 })
    const [g] = markerFeatures({ threads: [summary(1, { start: 249_250_000, end: 249_250_621 })], bins: [] }, region)
    expect(g).toMatchObject({ start: 249_250_000, end: 249_250_621 })
  })

  it('passes counts through', () => {
    const [f] = markerFeatures({ threads: [summary(1, { comment_count: 57 })], bins: [] }, region)
    expect(f).toMatchObject({ commentCount: 57 })
  })

  it('uniqueIds are unique across threads and stable across calls', () => {
    const many: Markers = { threads: Array.from({ length: 500 }, (_, i) => summary(i + 1)), bins: [] }
    const a = markerFeatures(many, region).map((f) => f.uniqueId)
    const b = markerFeatures(many, region).map((f) => f.uniqueId)
    expect(new Set(a).size).toBe(500)
    expect(a).toEqual(b)
  })

  it('the same thread has the same uniqueId in another region (it is the thread, not the block)', () => {
    const one: Markers = { threads: [summary(1)], bins: [] }
    expect(markerFeatures(one, region)[0]?.uniqueId).toBe(
      markerFeatures(one, { ...region, start: 4000, end: 9000 })[0]?.uniqueId,
    )
  })
})

describe('markerFeatures: bins and empty', () => {
  it('bins become bin features with the declared keys only', () => {
    const markers: Markers = {
      threads: [],
      bins: [
        { start: 0, end: 1000, count: 120 },
        { start: 1000, end: 2000, count: 1 },
      ],
    }
    const features = markerFeatures(markers, region)
    expect(features).toEqual([
      { kind: 'bin', uniqueId: 'bin:NC_000001.1:0:1000', refName: 'NC_000001.1', start: 0, end: 1000, count: 120 },
      { kind: 'bin', uniqueId: 'bin:NC_000001.1:1000:2000', refName: 'NC_000001.1', start: 1000, end: 2000, count: 1 },
    ])
    for (const f of features) expect(Object.keys(f).sort()).toEqual(BIN_KEYS)
  })

  it('bin ids use the requested refName and are unique per bin', () => {
    const bins = Array.from({ length: 100 }, (_, i) => ({ start: i * 100, end: (i + 1) * 100, count: i + 1 }))
    const ids = markerFeatures({ threads: [], bins }, { refName: 'chr1', start: 0, end: 10_000 }).map((f) => f.uniqueId)
    expect(new Set(ids).size).toBe(100)
    expect(ids[0]).toBe('bin:chr1:0:100')
  })

  it('threads win: when both are present, only threads are used', () => {
    const features = markerFeatures({ threads: [summary(1)], bins: [{ start: 0, end: 10, count: 9 }] }, region)
    expect(features.map((f) => f.kind)).toEqual(['thread'])
  })

  it('nothing at all gives an empty list', () => {
    expect(markerFeatures({ threads: [], bins: [] }, region)).toEqual([])
  })
})

describe('markerId and parseMarkerId', () => {
  it('thread round trip', () => {
    const id = markerId({ kind: 'thread', threadId: uuid(7) })
    expect(id).toBe(`thread:${uuid(7)}`)
    expect(parseMarkerId(id)).toEqual({ kind: 'thread', threadId: uuid(7) })
  })

  it.each([
    ['NC_000001.1'],
    ['chr1'],
    ['HLA-A*01:01'],
    ['a:b:c'],
    [':'],
    ['::1'],
    ['seq with space'],
    ['éü中文'],
    ['\u{1F600}'],
    ['bin'],
    ['thread:x'],
    ['12:34'],
  ])('bin round trip with refName %j', (refName) => {
    const id = markerId({ kind: 'bin', refName, start: 5, end: 99 })
    expect(parseMarkerId(id)).toEqual({ kind: 'bin', refName, start: 5, end: 99 })
  })

  it('bin round trip at 0 and at the largest safe integer', () => {
    const big = Number.MAX_SAFE_INTEGER
    expect(parseMarkerId(markerId({ kind: 'bin', refName: 's', start: 0, end: big }))).toEqual({
      kind: 'bin',
      refName: 's',
      start: 0,
      end: big,
    })
  })

  it('an upper-case thread uuid is accepted', () => {
    expect(parseMarkerId(`thread:${uuid(255).toUpperCase()}`)).toEqual({
      kind: 'thread',
      threadId: uuid(255).toUpperCase(),
    })
  })

  it.each([
    [''],
    ['thread:'],
    ['thread:not-a-uuid'],
    ['thread:00000000-0000-4000-8000-00000000000'], // one hex digit short
    ['thread:00000000-0000-4000-8000-0000000000000'], // one too long
    ['thread:00000000-0000-4000-8000-00000000000g'],
    ['thread:00000000-0000-4000-8000-000000000001:extra'],
    ['thread:00000000-0000-4000-8000-000000000001 '],
    [' thread:00000000-0000-4000-8000-000000000001'],
    ['Thread:00000000-0000-4000-8000-000000000001'],
    ['bin'],
    ['bin:'],
    ['bin:x:1'],
    ['bin:1:2'],
    ['bin::1:2'],
    ['bin:x:a:2'],
    ['bin:x:1:b'],
    ['bin:x:1.5:2'],
    ['bin:x:-1:2'],
    ['bin:x:1:-2'],
    ['bin:x:1:2:'],
    ['bin:x:1:2x'],
    ['bin:x: 1:2'],
    ['bin:x:9007199254740993:2'], // not a safe integer
    ['bin:x:1:9007199254740992'],
    ['bin:x:1e3:2'],
    ['bin:x:0x10:2'],
    ['x:thread:00000000-0000-4000-8000-000000000001'],
    ['feature:1'],
    ['nonsense'],
  ])('malformed id %j is undefined', (id) => {
    expect(parseMarkerId(id)).toBeUndefined()
  })

  it('a refName with a line break cannot be a marker id (printable names only)', () => {
    expect(parseMarkerId('bin:a\nb:1:2')).toBeUndefined()
  })

  it('ids made by markerFeatures parse back to the feature', () => {
    const features: MarkerFeature[] = markerFeatures(
      { threads: [summary(3)], bins: [] },
      { refName: 'x:y', start: 0, end: 10 },
    )
    expect(parseMarkerId(features[0]?.uniqueId ?? '')).toEqual({ kind: 'thread', threadId: uuid(3) })
    const bins = markerFeatures(
      { threads: [], bins: [{ start: 1, end: 2, count: 3 }] },
      { refName: 'x:y', start: 0, end: 10 },
    )
    expect(parseMarkerId(bins[0]?.uniqueId ?? '')).toEqual({ kind: 'bin', refName: 'x:y', start: 1, end: 2 })
  })
})

describe('markerCountText', () => {
  const thread = (commentCount: number): MarkerFeature => ({
    kind: 'thread',
    uniqueId: 'u',
    threadId: 't',
    refName: 'r',
    start: 0,
    end: 1,
    commentCount,
  })
  const bin = (count: number): MarkerFeature => ({ kind: 'bin', uniqueId: 'u', refName: 'r', start: 0, end: 1, count })

  it.each([
    [1, '1 comment'],
    [2, '2 comments'],
    [3, '3 comments'],
    [100, '100 comments'],
  ])('thread with %i', (n, text) => {
    expect(markerCountText(thread(n))).toBe(text)
  })

  it.each([
    [1, '1 comment in this bin'],
    [2, '2 comments in this bin'],
    [120, '120 comments in this bin'],
  ])('bin with %i', (n, text) => {
    expect(markerCountText(bin(n))).toBe(text)
  })
})

describe('SummaryCache', () => {
  it('stores and returns summaries by thread id', () => {
    const cache = new SummaryCache()
    expect(cache.get(uuid(1))).toBeUndefined()
    cache.set(summary(1))
    expect(cache.get(uuid(1))?.preview).toBe('preview 1')
    expect(cache.size).toBe(1)
  })

  it('the default limit is 5000', () => {
    expect(SUMMARY_CACHE_LIMIT).toBe(5000)
    const cache = new SummaryCache()
    for (let i = 1; i <= 5000; i++) cache.set(summary(i))
    expect(cache.size).toBe(5000)
    cache.set(summary(5001))
    expect(cache.size).toBe(5000)
    expect(cache.get(uuid(1))).toBeUndefined()
    expect(cache.get(uuid(2))).toBeDefined()
    expect(cache.get(uuid(5001))).toBeDefined()
  })

  it('evicts the oldest first', () => {
    const cache = new SummaryCache(3)
    for (const i of [1, 2, 3, 4, 5]) cache.set(summary(i))
    expect([1, 2, 3, 4, 5].map((i) => cache.get(uuid(i)) !== undefined)).toEqual([false, false, true, true, true])
    expect(cache.size).toBe(3)
  })

  it('setting an existing id replaces it and refreshes it as the newest', () => {
    const cache = new SummaryCache(3)
    cache.set(summary(1))
    cache.set(summary(2))
    cache.set(summary(3))
    cache.set(summary(1, { preview: 'updated' }))
    expect(cache.size).toBe(3)
    expect(cache.get(uuid(1))?.preview).toBe('updated')
    cache.set(summary(4)) // evicts 2, the oldest now
    expect(cache.get(uuid(2))).toBeUndefined()
    expect(cache.get(uuid(1))).toBeDefined()
    expect(cache.get(uuid(3))).toBeDefined()
    expect(cache.get(uuid(4))).toBeDefined()
  })

  it('re-setting the same id does not grow the cache or evict others', () => {
    const cache = new SummaryCache(2)
    cache.set(summary(1))
    cache.set(summary(2))
    for (let i = 0; i < 10; i++) cache.set(summary(2, { preview: String(i) }))
    expect(cache.size).toBe(2)
    expect(cache.get(uuid(1))).toBeDefined()
  })

  it('get does not refresh: reading an old entry does not save it from eviction', () => {
    const cache = new SummaryCache(2)
    cache.set(summary(1))
    cache.set(summary(2))
    cache.get(uuid(1))
    cache.set(summary(3))
    expect(cache.get(uuid(1))).toBeUndefined()
  })

  it('setAll adds every thread of a Markers, in order, evicting as it goes', () => {
    const cache = new SummaryCache(3)
    cache.setAll({ threads: [1, 2, 3, 4, 5].map((i) => summary(i)), bins: [] })
    expect(cache.size).toBe(3)
    expect([1, 2, 3, 4, 5].map((i) => cache.get(uuid(i)) !== undefined)).toEqual([false, false, true, true, true])
  })

  it('setAll with bins only adds nothing', () => {
    const cache = new SummaryCache()
    cache.setAll({ threads: [], bins: [{ start: 0, end: 10, count: 5 }] })
    expect(cache.size).toBe(0)
  })

  it('setAll with more entries than the limit in one call keeps the newest ones', () => {
    const cache = new SummaryCache()
    cache.setAll({ threads: Array.from({ length: 500 }, (_, i) => summary(i + 1)), bins: [] })
    cache.setAll({ threads: Array.from({ length: 500 }, (_, i) => summary(i + 501)), bins: [] })
    expect(cache.size).toBe(1000)
    expect(cache.get(uuid(1000))).toBeDefined()
  })

  it('clear empties it, and it can be used again', () => {
    const cache = new SummaryCache(2)
    cache.set(summary(1))
    cache.set(summary(2))
    cache.clear()
    expect(cache.size).toBe(0)
    expect(cache.get(uuid(1))).toBeUndefined()
    cache.set(summary(3))
    expect(cache.size).toBe(1)
  })

  it('a limit of 1 keeps only the newest', () => {
    const cache = new SummaryCache(1)
    cache.set(summary(1))
    cache.set(summary(2))
    expect(cache.size).toBe(1)
    expect(cache.get(uuid(2))).toBeDefined()
  })

  it('keeps the user text only in the cache: the summary is returned whole', () => {
    const cache = new SummaryCache()
    cache.set(summary(1, { preview: '<b>x</b>', author: { display_name: 'A<i>', deleted: false } }))
    expect(cache.get(uuid(1))).toMatchObject({ preview: '<b>x</b>', author: { display_name: 'A<i>', deleted: false } })
  })
})

describe('isThreadId', () => {
  it.each([uuid(1), uuid(255).toUpperCase(), '11111111-1111-4111-8111-111111111111'])('accepts %s', (id) => {
    expect(isThreadId(id)).toBe(true)
  })

  it.each([
    '',
    'x',
    'thread:' + uuid(1),
    ' ' + uuid(1),
    uuid(1) + ' ',
    `${uuid(1)}
`,
    uuid(1).slice(1),
    uuid(1) + '0',
    uuid(1).replace(/-/g, ''),
    '../' + uuid(1),
    uuid(1) + '/comments',
    '00000000-0000-4000-8000-00000000000g',
    '<script>',
  ])('rejects %j', (id) => {
    expect(isThreadId(id)).toBe(false)
  })
})
