// @vitest-environment jsdom
import { afterEach, describe, expect, it, vi } from 'vitest'
import {
  clearDrafts,
  keep,
  keepEdit,
  keepReply,
  takeEdit,
  take,
  takeReply,
  type EditDraft,
} from '../../src/comments/draftStore'

const KEY = 'gb.edit-draft'
const ACC = 'GCF_000000001.1'
const T1 = '11111111-1111-4111-8111-111111111111'
const T2 = '22222222-2222-4222-8222-222222222222'
const edit: EditDraft = {
  accession: ACC,
  threadId: T1,
  commentId: '33333333-3333-4333-8333-333333333333',
  baseRevision: 2,
  body: 'an <b>edit</b>\nline 2 **x**',
}

afterEach(() => {
  vi.useRealTimers()
  vi.restoreAllMocks()
  sessionStorage.clear()
})

describe('the edit slot', () => {
  it('round-trips an edit unchanged', () => {
    keepEdit(edit)
    expect(takeEdit(ACC, T1)).toEqual(edit)
  })

  it('take removes it', () => {
    keepEdit(edit)
    takeEdit(ACC, T1)
    expect(sessionStorage.getItem(KEY)).toBeNull()
    expect(takeEdit(ACC, T1)).toBeUndefined()
  })

  it('returns nothing when nothing was kept', () => {
    expect(takeEdit(ACC, T1)).toBeUndefined()
  })

  it('has one slot: a later keep replaces the earlier edit', () => {
    keepEdit(edit)
    keepEdit({ ...edit, threadId: T2, body: 'newer' })
    expect(takeEdit(ACC, T1)).toBeUndefined()
    expect(takeEdit(ACC, T2)?.body).toBe('newer')
  })

  it('another thread or assembly gets nothing and leaves the edit in place', () => {
    keepEdit(edit)
    expect(takeEdit(ACC, T2)).toBeUndefined()
    expect(takeEdit('GCF_000000002.1', T1)).toBeUndefined()
    expect(sessionStorage.getItem(KEY)).not.toBeNull()
    expect(takeEdit(ACC, T1)).toEqual(edit)
  })

  it('keeps an empty body', () => {
    keepEdit({ ...edit, body: '' })
    expect(takeEdit(ACC, T1)?.body).toBe('')
  })

  it('is independent of the draft and reply slots', () => {
    keep({
      accession: ACC,
      target: { kind: 'range', region: { refName: 'a', start: 0, end: 5 } },
      id: 'x',
      body: 'draft',
      sequence: 'a',
      start: '1',
      end: '5',
    })
    keepReply({ accession: ACC, threadId: T1, id: 'y', body: 'reply' })
    keepEdit(edit)
    expect(takeEdit(ACC, T1)).toEqual(edit)
    expect(takeReply(ACC, T1)?.body).toBe('reply')
    expect(take(ACC)?.body).toBe('draft')
  })

  describe('age limit of one hour', () => {
    const at = (offsetMs: number) => {
      vi.useFakeTimers()
      vi.setSystemTime(new Date('2026-12-16T10:00:00Z'))
      keepEdit(edit)
      vi.setSystemTime(new Date('2026-12-16T10:00:00Z').getTime() + offsetMs)
    }
    it('takes one kept 59 minutes ago and exactly one hour ago', () => {
      at(59 * 60_000)
      expect(takeEdit(ACC, T1)).toEqual(edit)
      at(60 * 60_000)
      expect(takeEdit(ACC, T1)).toEqual(edit)
    })
    it('drops and removes one older than an hour', () => {
      at(60 * 60_000 + 1)
      expect(takeEdit(ACC, T1)).toBeUndefined()
      expect(sessionStorage.getItem(KEY)).toBeNull()
    })
    it('drops a stale one even when asked for another thread', () => {
      at(2 * 60 * 60_000)
      expect(takeEdit(ACC, T2)).toBeUndefined()
      expect(sessionStorage.getItem(KEY)).toBeNull()
    })
  })

  describe('a malformed slot gives nothing, never throws, and is removed', () => {
    const ok = { ...edit, savedAt: Date.now() }
    it.each([
      ['not JSON', '{oops'],
      ['null', 'null'],
      ['a number', '42'],
      ['a string', '"x"'],
      ['an empty object', '{}'],
      ['missing body', JSON.stringify({ ...ok, body: undefined })],
      ['body not a string', JSON.stringify({ ...ok, body: 5 })],
      ['commentId not a string', JSON.stringify({ ...ok, commentId: 1 })],
      ['missing commentId', JSON.stringify({ ...ok, commentId: undefined })],
      ['threadId not a string', JSON.stringify({ ...ok, threadId: 1 })],
      ['accession not a string', JSON.stringify({ ...ok, accession: null })],
      ['missing baseRevision', JSON.stringify({ ...ok, baseRevision: undefined })],
      ['baseRevision a string', JSON.stringify({ ...ok, baseRevision: '2' })],
      ['baseRevision zero', JSON.stringify({ ...ok, baseRevision: 0 })],
      ['baseRevision negative', JSON.stringify({ ...ok, baseRevision: -1 })],
      ['baseRevision fractional', JSON.stringify({ ...ok, baseRevision: 1.5 })],
      [
        'baseRevision beyond safe integers',
        '{"accession":"' +
          ACC +
          '","threadId":"' +
          T1 +
          '","commentId":"c","baseRevision":1e300,"body":"b","savedAt":' +
          String(Date.now()) +
          '}',
      ],
      ['missing savedAt', JSON.stringify(edit)],
      ['savedAt a string', JSON.stringify({ ...ok, savedAt: 'now' })],
    ])('%s', (_name, raw) => {
      sessionStorage.setItem(KEY, raw)
      expect(takeEdit(ACC, T1)).toBeUndefined()
      expect(sessionStorage.getItem(KEY)).toBeNull()
    })

    it('extra properties are not passed on', () => {
      sessionStorage.setItem(KEY, JSON.stringify({ ...ok, evil: '<script>' }))
      expect(takeEdit(ACC, T1)).toEqual(edit)
    })
  })

  describe('storage that throws', () => {
    it('keepEdit swallows a write error', () => {
      vi.spyOn(Storage.prototype, 'setItem').mockImplementation(() => {
        throw new DOMException('full', 'QuotaExceededError')
      })
      expect(() => {
        keepEdit(edit)
      }).not.toThrow()
    })
    it('takeEdit swallows a read error', () => {
      keepEdit(edit)
      vi.spyOn(Storage.prototype, 'getItem').mockImplementation(() => {
        throw new DOMException('denied', 'SecurityError')
      })
      expect(takeEdit(ACC, T1)).toBeUndefined()
    })
    it('takeEdit does not throw when removing fails', () => {
      keepEdit(edit)
      vi.spyOn(Storage.prototype, 'removeItem').mockImplementation(() => {
        throw new DOMException('denied', 'SecurityError')
      })
      expect(() => takeEdit(ACC, T1)).not.toThrow()
    })
  })
})

describe('clearDrafts', () => {
  it('removes the edit slot with the others', () => {
    keepEdit(edit)
    keepReply({ accession: ACC, threadId: T1, id: 'y', body: 'reply' })
    clearDrafts()
    expect(sessionStorage.getItem(KEY)).toBeNull()
    expect(takeEdit(ACC, T1)).toBeUndefined()
    expect(takeReply(ACC, T1)).toBeUndefined()
  })
  it('does not throw when storage fails', () => {
    vi.spyOn(Storage.prototype, 'removeItem').mockImplementation(() => {
      throw new DOMException('denied', 'SecurityError')
    })
    expect(() => {
      clearDrafts()
    }).not.toThrow()
  })
})
