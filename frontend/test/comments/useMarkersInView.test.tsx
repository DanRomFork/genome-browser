// @vitest-environment jsdom
import { act, renderHook } from '@testing-library/react'
import type { ReactNode } from 'react'
import { describe, expect, it, vi } from 'vitest'
import { ApiProvider, type Api } from '../../src/api/ApiContext'
import type { CommentsApi, Markers } from '../../src/api/comments'
import { useComments } from '../../src/comments/CommentsContext'
import { useMarkersInView } from '../../src/comments/useMarkersInView'
import type { Region } from '../../src/genome/location'
import { TestCommentsProvider } from '../support/commentsProvider'
import { fakeAccounts, fakeComments } from '../support/fakeApi'

const ASSEMBLY = 'GCF_000000001.1'
const A: Region = { refName: 'NC_000001.1', start: 0, end: 1000 }
const B: Region = { refName: 'NC_000001.1', start: 5000, end: 6000 }

function deferred() {
  let resolve!: (m: Markers) => void
  const promise = new Promise<Markers>((r) => {
    resolve = r
  })
  return { promise, resolve }
}

function setup(getMarkers: CommentsApi['getMarkers']) {
  const api: Api = {
    comments: fakeComments({ getMarkers }),
    accounts: fakeAccounts(),
    catalog: { listAssemblies: () => Promise.resolve([]), getJBrowseConfig: () => Promise.reject(new Error('unused')) },
  }
  const wrapper = ({ children }: { children: ReactNode }) => (
    <ApiProvider api={api}>
      <TestCommentsProvider accession={ASSEMBLY}>{children}</TestCommentsProvider>
    </ApiProvider>
  )
  return renderHook(
    ({ region }: { region: Region }) => ({ ...useMarkersInView(ASSEMBLY, region), refresh: useComments().refresh }),
    {
      wrapper,
      initialProps: { region: A },
    },
  )
}

const none: Markers = { threads: [], bins: [] }

describe('useMarkersInView', () => {
  it('makes one call per region with the accession, region fields and an AbortSignal', async () => {
    const getMarkers = vi.fn<CommentsApi['getMarkers']>(() => Promise.resolve(none))
    const { result } = setup(getMarkers)
    expect(result.current.status).toBe('loading')
    await act(async () => {
      await Promise.resolve()
    })
    expect(result.current.status).toBe('ok')
    expect(getMarkers).toHaveBeenCalledTimes(1)
    const [asm, seq, start, end, signal] = getMarkers.mock.calls[0] ?? []
    expect([asm, seq, start, end]).toEqual([ASSEMBLY, 'NC_000001.1', 0, 1000])
    expect(signal).toBeInstanceOf(AbortSignal)
  })

  it('a new region aborts the old signal and calls again; the old late answer never shows', async () => {
    const first = deferred()
    const second = deferred()
    const signals: (AbortSignal | undefined)[] = []
    const getMarkers = vi.fn<CommentsApi['getMarkers']>((_a, _s, start, _e, signal) => {
      signals.push(signal)
      return start === 0 ? first.promise : second.promise
    })
    const { result, rerender } = setup(getMarkers)
    rerender({ region: B })
    expect(getMarkers).toHaveBeenCalledTimes(2)
    expect(getMarkers.mock.calls[1]?.slice(0, 4)).toEqual([ASSEMBLY, 'NC_000001.1', 5000, 6000])
    expect(signals[0]?.aborted).toBe(true)
    expect(signals[1]?.aborted).toBe(false)
    const old: Markers = { threads: [], bins: [{ start: 0, end: 10, count: 99 }] }
    await act(async () => {
      first.resolve(old)
      await first.promise
    })
    expect(result.current.status).toBe('loading')
    await act(async () => {
      second.resolve(none)
      await second.promise
    })
    expect(result.current.status === 'ok' && result.current.value).toEqual(none)
  })

  it('the same values in a new object make no new call', async () => {
    const getMarkers = vi.fn<CommentsApi['getMarkers']>(() => Promise.resolve(none))
    const { rerender } = setup(getMarkers)
    rerender({ region: { ...A } })
    rerender({ region: { ...A } })
    await act(async () => {
      await Promise.resolve()
    })
    expect(getMarkers).toHaveBeenCalledTimes(1)
  })

  it('aborts on unmount', () => {
    let signal: AbortSignal | undefined
    const { unmount } = setup((_a, _s, _st, _e, s) => {
      signal = s
      return new Promise<Markers>(() => undefined)
    })
    expect(signal?.aborted).toBe(false)
    unmount()
    expect(signal?.aborted).toBe(true)
  })

  it('while a new region loads, previous holds the last answer; then the new answer replaces it', async () => {
    const first: Markers = { threads: [], bins: [{ start: 0, end: 10, count: 1 }] }
    const second = deferred()
    const getMarkers = vi.fn<CommentsApi['getMarkers']>((_a, _s, start) =>
      start === 0 ? Promise.resolve(first) : second.promise,
    )
    const { result, rerender } = setup(getMarkers)
    expect(result.current.previous).toBeUndefined()
    await act(async () => {
      await Promise.resolve()
    })
    expect(result.current.previous).toBe(first)
    rerender({ region: B })
    expect(result.current.status).toBe('loading')
    expect(result.current.previous).toBe(first)
    await act(async () => {
      second.resolve(none)
      await second.promise
    })
    expect(result.current.status).toBe('ok')
    expect(result.current.previous).toBe(none)
  })

  it('refresh() (after a write) makes one more request for the same region, and the new answer replaces the old', async () => {
    const answers: Markers[] = [none, { threads: [], bins: [{ start: 0, end: 10, count: 2 }] }]
    let calls = 0
    const getMarkers = vi.fn<CommentsApi['getMarkers']>(() => Promise.resolve(answers[calls++] ?? none))
    const { result } = setup(getMarkers)
    await act(async () => {
      await Promise.resolve()
    })
    expect(getMarkers).toHaveBeenCalledTimes(1)
    act(() => {
      result.current.refresh()
    })
    await act(async () => {
      await Promise.resolve()
    })
    expect(getMarkers).toHaveBeenCalledTimes(2)
    const [asm, seq, start, end] = getMarkers.mock.calls[1] ?? []
    expect([asm, seq, start, end]).toEqual([ASSEMBLY, 'NC_000001.1', 0, 1000])
    expect(result.current.status).toBe('ok')
    expect(result.current.previous).toBe(answers[1])
  })

  it('a refresh while a request is pending aborts it', () => {
    const signals: (AbortSignal | undefined)[] = []
    const getMarkers = vi.fn<CommentsApi['getMarkers']>((_a, _s, _st, _e, signal) => {
      signals.push(signal)
      return new Promise<Markers>(() => undefined)
    })
    const { result } = setup(getMarkers)
    act(() => {
      result.current.refresh()
    })
    expect(signals[0]?.aborted).toBe(true)
    expect(signals[1]?.aborted).toBe(false)
  })
})
