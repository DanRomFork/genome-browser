// @vitest-environment jsdom
import { afterEach, describe, expect, it, vi } from 'vitest'
import { keep, keepReply, take, takeReply, type Draft, type ReplyDraft } from '../../src/comments/draftStore'

const KEY = 'gb.reply-draft'
const ACC = 'GCF_000000001.1'
const T1 = '11111111-1111-4111-8111-111111111111'
const T2 = '22222222-2222-4222-8222-222222222222'
const reply: ReplyDraft = {
  accession: ACC,
  threadId: T1,
  id: '33333333-3333-4333-8333-333333333333',
  body: 'a <b>reply</b>\nline 2',
}

afterEach(() => {
  vi.useRealTimers()
  vi.restoreAllMocks()
  sessionStorage.clear()
})

describe('the reply slot', () => {
  it('round-trips a reply unchanged', () => {
    keepReply(reply)
    expect(takeReply(ACC, T1)).toEqual(reply)
  })

  it('take removes it', () => {
    keepReply(reply)
    takeReply(ACC, T1)
    expect(sessionStorage.getItem(KEY)).toBeNull()
    expect(takeReply(ACC, T1)).toBeUndefined()
  })

  it('returns nothing when nothing was kept', () => {
    expect(takeReply(ACC, T1)).toBeUndefined()
  })

  it('has one slot: a later keep replaces the earlier reply', () => {
    keepReply(reply)
    keepReply({ ...reply, threadId: T2, body: 'newer' })
    expect(takeReply(ACC, T1)).toBeUndefined()
    expect(takeReply(ACC, T2)?.body).toBe('newer')
  })

  it('another thread or assembly gets nothing and leaves the reply in place', () => {
    keepReply(reply)
    expect(takeReply(ACC, T2)).toBeUndefined()
    expect(takeReply('GCF_000000002.1', T1)).toBeUndefined()
    expect(sessionStorage.getItem(KEY)).not.toBeNull()
    expect(takeReply(ACC, T1)).toEqual(reply)
  })

  it('is independent of the new-thread draft slot', () => {
    const draft: Draft = {
      accession: ACC,
      target: { kind: 'range', region: { refName: 'a', start: 0, end: 5 } },
      id: 'x',
      body: 'draft',
      sequence: 'a',
      start: '1',
      end: '5',
    }
    keep(draft)
    keepReply(reply)
    expect(take(ACC)).toEqual(draft)
    expect(takeReply(ACC, T1)).toEqual(reply)
  })

  it('keeps an empty body', () => {
    keepReply({ ...reply, body: '' })
    expect(takeReply(ACC, T1)?.body).toBe('')
  })

  describe('age limit of one hour', () => {
    const at = (offsetMs: number) => {
      vi.useFakeTimers()
      vi.setSystemTime(new Date('2026-12-16T10:00:00Z'))
      keepReply(reply)
      vi.setSystemTime(new Date('2026-12-16T10:00:00Z').getTime() + offsetMs)
    }
    it('takes one kept 59 minutes ago and exactly one hour ago', () => {
      at(59 * 60_000)
      expect(takeReply(ACC, T1)).toEqual(reply)
      at(60 * 60_000)
      expect(takeReply(ACC, T1)).toEqual(reply)
    })
    it('drops and removes one older than an hour', () => {
      at(60 * 60_000 + 1)
      expect(takeReply(ACC, T1)).toBeUndefined()
      expect(sessionStorage.getItem(KEY)).toBeNull()
    })
    it('drops a stale one even when asked for another thread', () => {
      at(2 * 60 * 60_000)
      expect(takeReply(ACC, T2)).toBeUndefined()
      expect(sessionStorage.getItem(KEY)).toBeNull()
    })
  })

  describe('a malformed slot gives nothing, never throws, and is removed', () => {
    const ok = { ...reply, savedAt: Date.now() }
    it.each([
      ['not JSON', '{oops'],
      ['null', 'null'],
      ['a number', '42'],
      ['a string', '"x"'],
      ['an array', '[]'],
      ['an empty object', '{}'],
      ['missing body', JSON.stringify({ ...ok, body: undefined })],
      ['body not a string', JSON.stringify({ ...ok, body: 5 })],
      ['id not a string', JSON.stringify({ ...ok, id: 1 })],
      ['missing id', JSON.stringify({ ...ok, id: undefined })],
      ['threadId not a string', JSON.stringify({ ...ok, threadId: 1 })],
      ['accession not a string', JSON.stringify({ ...ok, accession: null })],
      ['missing savedAt', JSON.stringify(reply)],
      ['savedAt a string', JSON.stringify({ ...ok, savedAt: 'now' })],
    ])('%s', (_name, raw) => {
      sessionStorage.setItem(KEY, raw)
      expect(takeReply(ACC, T1)).toBeUndefined()
      expect(sessionStorage.getItem(KEY)).toBeNull()
    })
  })

  describe('storage that throws', () => {
    it('keepReply swallows a write error', () => {
      vi.spyOn(Storage.prototype, 'setItem').mockImplementation(() => {
        throw new DOMException('full', 'QuotaExceededError')
      })
      expect(() => {
        keepReply(reply)
      }).not.toThrow()
    })
    it('takeReply swallows a read error', () => {
      keepReply(reply)
      vi.spyOn(Storage.prototype, 'getItem').mockImplementation(() => {
        throw new DOMException('denied', 'SecurityError')
      })
      expect(takeReply(ACC, T1)).toBeUndefined()
    })
    it('takeReply does not throw when removing fails', () => {
      keepReply(reply)
      vi.spyOn(Storage.prototype, 'removeItem').mockImplementation(() => {
        throw new DOMException('denied', 'SecurityError')
      })
      expect(() => takeReply(ACC, T1)).not.toThrow()
    })
  })
})
