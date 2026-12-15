// @vitest-environment jsdom
import { act, renderHook, waitFor } from '@testing-library/react'
import { StrictMode } from 'react'
import { describe, expect, it } from 'vitest'
import { useAsync } from '../../src/genome/useAsync'

interface Pending {
  signal: AbortSignal
  resolve: (v: string) => void
  reject: (e: unknown) => void
}

function makeRun() {
  const calls: Pending[] = []
  const run = (signal: AbortSignal) =>
    new Promise<string>((resolve, reject) => {
      calls.push({ signal, resolve, reject })
    })
  return { calls, run }
}

describe('useAsync', () => {
  it('starts loading, then reports the value', async () => {
    const { calls, run } = makeRun()
    const { result } = renderHook(() => useAsync(run))
    expect(result.current.status).toBe('loading')
    await act(async () => {
      calls[0].resolve('hi')
      await Promise.resolve()
    })
    await waitFor(() => {
      expect(result.current).toMatchObject({ status: 'ok', value: 'hi' })
    })
  })

  it('reports an error', async () => {
    const { calls, run } = makeRun()
    const { result } = renderHook(() => useAsync(run))
    const boom = new Error('boom')
    await act(async () => {
      calls[0].reject(boom)
      await Promise.resolve()
    })
    await waitFor(() => {
      expect(result.current).toMatchObject({ status: 'error', error: boom })
    })
  })

  it('aborts on unmount and ignores the late result', async () => {
    const { calls, run } = makeRun()
    const { result, unmount } = renderHook(() => useAsync(run))
    expect(calls[0].signal.aborted).toBe(false)
    unmount()
    expect(calls[0].signal.aborted).toBe(true)
    calls[0].resolve('late')
    await Promise.resolve()
    expect(result.current.status).toBe('loading')
  })

  it('aborts the previous call when run changes and ignores its stale result', async () => {
    const a = makeRun()
    const b = makeRun()
    const { result, rerender } = renderHook(({ run }) => useAsync(run), { initialProps: { run: a.run } })
    rerender({ run: b.run })
    expect(a.calls[0].signal.aborted).toBe(true)
    expect(b.calls[0].signal.aborted).toBe(false)
    expect(result.current.status).toBe('loading')
    await act(async () => {
      a.calls[0].resolve('stale')
      await Promise.resolve()
    })
    expect(result.current.status).toBe('loading')
    await act(async () => {
      b.calls[0].resolve('fresh')
      await Promise.resolve()
    })
    await waitFor(() => {
      expect(result.current).toMatchObject({ status: 'ok', value: 'fresh' })
    })
  })

  it('ignores a stale rejection from an aborted call', async () => {
    const a = makeRun()
    const b = makeRun()
    const { result, rerender } = renderHook(({ run }) => useAsync(run), { initialProps: { run: a.run } })
    rerender({ run: b.run })
    await act(async () => {
      a.calls[0].reject(new Error('aborted'))
      await Promise.resolve()
    })
    expect(result.current.status).toBe('loading')
  })

  it('retry aborts the old call, shows loading and runs again', async () => {
    const { calls, run } = makeRun()
    const { result } = renderHook(() => useAsync(run))
    await act(async () => {
      calls[0].reject(new Error('first'))
      await Promise.resolve()
    })
    await waitFor(() => {
      expect(result.current.status).toBe('error')
    })
    act(() => {
      result.current.retry()
    })
    expect(calls).toHaveLength(2)
    expect(result.current.status).toBe('loading')
    await act(async () => {
      calls[1].resolve('second')
      await Promise.resolve()
    })
    await waitFor(() => {
      expect(result.current).toMatchObject({ status: 'ok', value: 'second' })
    })
  })

  it('under StrictMode uses one result and aborts the first signal', async () => {
    const { calls, run } = makeRun()
    const { result } = renderHook(() => useAsync(run), { wrapper: StrictMode })
    expect(calls.length).toBeGreaterThanOrEqual(2)
    expect(calls[0].signal.aborted).toBe(true)
    const live = calls[calls.length - 1]
    expect(live.signal.aborted).toBe(false)
    await act(async () => {
      calls[0].resolve('discarded')
      live.resolve('used')
      await Promise.resolve()
    })
    await waitFor(() => {
      expect(result.current).toMatchObject({ status: 'ok', value: 'used' })
    })
  })

  describe('key', () => {
    it('a new key runs the same function again and aborts the previous call', async () => {
      const { calls, run } = makeRun()
      const { result, rerender } = renderHook(({ key }) => useAsync(run, key), { initialProps: { key: 0 } })
      await act(async () => {
        calls[0].resolve('one')
        await Promise.resolve()
      })
      await waitFor(() => {
        expect(result.current).toMatchObject({ status: 'ok', value: 'one' })
      })
      rerender({ key: 1 })
      expect(calls).toHaveLength(2)
      expect(calls[0].signal.aborted).toBe(true)
      expect(result.current.status).toBe('loading')
      await act(async () => {
        calls[1].resolve('two')
        await Promise.resolve()
      })
      await waitFor(() => {
        expect(result.current).toMatchObject({ status: 'ok', value: 'two' })
      })
    })

    it('the same key and the same function make no new call, however often it renders', () => {
      const { calls, run } = makeRun()
      const { rerender } = renderHook(({ key }) => useAsync(run, key), { initialProps: { key: 3 } })
      rerender({ key: 3 })
      rerender({ key: 3 })
      expect(calls).toHaveLength(1)
      expect(calls[0].signal.aborted).toBe(false)
    })

    it('with no key (the default) rendering again makes no new call', () => {
      const { calls, run } = makeRun()
      const { rerender } = renderHook(() => useAsync(run))
      rerender()
      expect(calls).toHaveLength(1)
    })

    it('a late answer for the old key never shows, not even after the new one arrived', async () => {
      const { calls, run } = makeRun()
      const { result, rerender } = renderHook(({ key }) => useAsync(run, key), { initialProps: { key: 0 } })
      rerender({ key: 1 })
      await act(async () => {
        calls[0].resolve('old')
        await Promise.resolve()
      })
      expect(result.current.status).toBe('loading')
      await act(async () => {
        calls[1].resolve('new')
        await Promise.resolve()
      })
      await waitFor(() => {
        expect(result.current).toMatchObject({ status: 'ok', value: 'new' })
      })
      await act(async () => {
        calls[0].reject(new Error('late'))
        await Promise.resolve()
      })
      expect(result.current).toMatchObject({ status: 'ok', value: 'new' })
    })

    it('retry still works after a key change', async () => {
      const { calls, run } = makeRun()
      const { result, rerender } = renderHook(({ key }) => useAsync(run, key), { initialProps: { key: 0 } })
      rerender({ key: 1 })
      await act(async () => {
        calls[1].reject(new Error('boom'))
        await Promise.resolve()
      })
      await waitFor(() => {
        expect(result.current.status).toBe('error')
      })
      act(() => {
        result.current.retry()
      })
      expect(calls).toHaveLength(3)
      await act(async () => {
        calls[2].resolve('again')
        await Promise.resolve()
      })
      await waitFor(() => {
        expect(result.current).toMatchObject({ status: 'ok', value: 'again' })
      })
    })

    it('a key change after an error runs again and leaves the error state', async () => {
      const { calls, run } = makeRun()
      const { result, rerender } = renderHook(({ key }) => useAsync(run, key), { initialProps: { key: 0 } })
      await act(async () => {
        calls[0].reject(new Error('boom'))
        await Promise.resolve()
      })
      await waitFor(() => {
        expect(result.current.status).toBe('error')
      })
      rerender({ key: 1 })
      expect(result.current.status).toBe('loading')
      expect(calls).toHaveLength(2)
    })
  })
})
