// @vitest-environment jsdom
import { useEffect } from 'react'
import { act, render, screen, waitFor } from '@testing-library/react'
import { describe, expect, it, vi } from 'vitest'
import type { Me } from '../../src/api/accounts'
import { ApiProvider, type Api } from '../../src/api/ApiContext'
import { SessionProvider, useSession, type SessionControl } from '../../src/account/SessionContext'
import { fakeAccounts, fakeComments } from '../support/fakeApi'

const ann: Me = { email: 'ann@example.org', display_name: 'Ann', created_at: '2026-12-06T10:00:00Z' }
const bob: Me = { email: 'bob@example.org', display_name: 'Bob', created_at: '2026-12-06T10:00:00Z' }

interface Deferred<T> {
  promise: Promise<T>
  resolve: (v: T) => void
  reject: (e: unknown) => void
}
function deferred<T>(): Deferred<T> {
  let resolve!: (v: T) => void
  let reject!: (e: unknown) => void
  const promise = new Promise<T>((res, rej) => {
    resolve = res
    reject = rej
  })
  return { promise, resolve, reject }
}

const holder: { control?: SessionControl } = {}
function Probe() {
  const c = useSession()
  useEffect(() => {
    holder.control = c
  })
  const s = c.state
  return <p data-testid="state">{s.status === 'signedIn' ? `signedIn:${s.me.display_name}` : s.status}</p>
}

function renderSession(getSession: (signal: AbortSignal) => Promise<Me | undefined>) {
  const api: Api = {
    comments: fakeComments(),
    accounts: fakeAccounts({ getSession }),
    catalog: { listAssemblies: () => Promise.resolve([]), getJBrowseConfig: () => Promise.reject(new Error('unused')) },
  }
  return render(
    <ApiProvider api={api}>
      <SessionProvider>
        <Probe />
      </SessionProvider>
    </ApiProvider>,
  )
}
const state = () => screen.getByTestId('state').textContent
const ctl = () => {
  if (!holder.control) throw new Error('no control')
  return holder.control
}

describe('SessionProvider', () => {
  it('starts loading, then anonymous when there is no user', async () => {
    const d = deferred<Me | undefined>()
    renderSession(() => d.promise)
    expect(state()).toBe('loading')
    await act(async () => {
      d.resolve(undefined)
      await d.promise
    })
    expect(state()).toBe('anonymous')
  })

  it('becomes signedIn with the user', async () => {
    renderSession(() => Promise.resolve(ann))
    await waitFor(() => {
      expect(state()).toBe('signedIn:Ann')
    })
  })

  it('becomes unknown, keeping the error, when getSession fails', async () => {
    const error = new Error('boom')
    renderSession(() => Promise.reject(error))
    // The control is published from an effect, so read it inside the wait too.
    await waitFor(() => {
      expect(state()).toBe('unknown')
      expect(ctl().state).toEqual({ status: 'unknown', error })
    })
  })

  it('calls getSession once on mount', async () => {
    const getSession = vi.fn(() => Promise.resolve(undefined))
    renderSession(getSession)
    await waitFor(() => {
      expect(state()).toBe('anonymous')
    })
    expect(getSession).toHaveBeenCalledTimes(1)
  })

  it('signedIn(me) sets the user without another request', async () => {
    const getSession = vi.fn(() => Promise.resolve(undefined))
    renderSession(getSession)
    await waitFor(() => {
      expect(state()).toBe('anonymous')
    })
    act(() => {
      ctl().signedIn(bob)
    })
    expect(state()).toBe('signedIn:Bob')
    expect(getSession).toHaveBeenCalledTimes(1)
  })

  it('signedOut() makes it anonymous', async () => {
    renderSession(() => Promise.resolve(ann))
    await waitFor(() => {
      expect(state()).toBe('signedIn:Ann')
    })
    act(() => {
      ctl().signedOut()
    })
    expect(state()).toBe('anonymous')
  })

  it('a late getSession response is ignored after signedIn', async () => {
    const d = deferred<Me | undefined>()
    let signal: AbortSignal | undefined
    renderSession((s) => {
      signal = s
      return d.promise
    })
    act(() => {
      ctl().signedIn(bob)
    })
    expect(signal?.aborted).toBe(true)
    await act(async () => {
      d.resolve(ann)
      await d.promise
    })
    expect(state()).toBe('signedIn:Bob')
  })

  it('a late getSession response is ignored after signedOut', async () => {
    const d = deferred<Me | undefined>()
    renderSession(() => d.promise)
    act(() => {
      ctl().signedOut()
    })
    await act(async () => {
      d.resolve(ann)
      await d.promise
    })
    expect(state()).toBe('anonymous')
  })

  it('a late failure is ignored after signedIn', async () => {
    const d = deferred<Me | undefined>()
    renderSession(() => d.promise)
    act(() => {
      ctl().signedIn(bob)
    })
    await act(async () => {
      d.reject(new Error('late'))
      await d.promise.catch(() => undefined)
    })
    expect(state()).toBe('signedIn:Bob')
  })

  it('refresh refetches and applies the new answer', async () => {
    const getSession = vi.fn<(s: AbortSignal) => Promise<Me | undefined>>()
    getSession.mockResolvedValueOnce(ann).mockResolvedValueOnce(undefined)
    renderSession(getSession)
    await waitFor(() => {
      expect(state()).toBe('signedIn:Ann')
    })
    act(() => {
      ctl().refresh()
    })
    await waitFor(() => {
      expect(state()).toBe('anonymous')
    })
    expect(getSession).toHaveBeenCalledTimes(2)
  })

  it('refresh aborts the in-flight fetch: only the newest answer counts', async () => {
    const first = deferred<Me | undefined>()
    const second = deferred<Me | undefined>()
    const signals: AbortSignal[] = []
    const answers = [first, second]
    renderSession((s) => {
      signals.push(s)
      const next = answers.shift()
      if (!next) throw new Error('unexpected call')
      return next.promise
    })
    act(() => {
      ctl().refresh()
    })
    expect(signals[0]?.aborted).toBe(true)
    expect(signals[1]?.aborted).toBe(false)
    await act(async () => {
      second.resolve(bob)
      await second.promise
    })
    await act(async () => {
      first.resolve(ann)
      await first.promise
    })
    expect(state()).toBe('signedIn:Bob')
  })

  it('a failed refresh keeps a known signedIn state (same user)', async () => {
    const getSession = vi.fn<(s: AbortSignal) => Promise<Me | undefined>>()
    getSession.mockResolvedValueOnce(ann).mockRejectedValueOnce(new Error('offline'))
    renderSession(getSession)
    await waitFor(() => {
      expect(state()).toBe('signedIn:Ann')
      expect(ctl().state.status).toBe('signedIn')
    })
    const before = ctl().state
    act(() => {
      ctl().refresh()
    })
    await waitFor(() => {
      expect(getSession).toHaveBeenCalledTimes(2)
    })
    await act(async () => {
      await Promise.resolve()
    })
    await waitFor(() => {
      expect(state()).toBe('signedIn:Ann')
      expect(ctl().state).toEqual(before)
    })
  })

  it('a failed refresh from anonymous becomes unknown', async () => {
    const error = new Error('offline')
    const getSession = vi.fn<(s: AbortSignal) => Promise<Me | undefined>>()
    getSession.mockResolvedValueOnce(undefined).mockRejectedValueOnce(error)
    renderSession(getSession)
    await waitFor(() => {
      expect(state()).toBe('anonymous')
    })
    act(() => {
      ctl().refresh()
    })
    // The control is published from an effect, so read it inside the wait too.
    await waitFor(() => {
      expect(state()).toBe('unknown')
      expect(ctl().state).toEqual({ status: 'unknown', error })
    })
  })

  it('a successful refresh after a failed one still updates a signed-in user', async () => {
    const getSession = vi.fn<(s: AbortSignal) => Promise<Me | undefined>>()
    getSession.mockResolvedValueOnce(ann).mockRejectedValueOnce(new Error('offline')).mockResolvedValueOnce(undefined)
    renderSession(getSession)
    await waitFor(() => {
      expect(state()).toBe('signedIn:Ann')
    })
    act(() => {
      ctl().refresh()
    })
    await waitFor(() => {
      expect(getSession).toHaveBeenCalledTimes(2)
    })
    act(() => {
      ctl().refresh()
    })
    await waitFor(() => {
      expect(state()).toBe('anonymous')
    })
  })

  it('aborts the fetch on unmount', () => {
    let signal: AbortSignal | undefined
    const { unmount } = renderSession((s) => {
      signal = s
      return new Promise<Me | undefined>(() => undefined)
    })
    expect(signal?.aborted).toBe(false)
    unmount()
    expect(signal?.aborted).toBe(true)
  })
})

describe('useSession', () => {
  it('throws outside a provider', () => {
    const spy = vi.spyOn(console, 'error').mockImplementation(() => undefined)
    try {
      expect(() => render(<Probe />)).toThrow('useSession must be used inside a SessionProvider')
    } finally {
      spy.mockRestore()
    }
  })
})
