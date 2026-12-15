// @vitest-environment jsdom
import { act, render, screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { MemoryRouter, Route, Routes, useLocation, useNavigate } from 'react-router'
import { describe, expect, it, vi } from 'vitest'
import { SessionProvider } from '../../src/account/SessionContext'
import { ApiProvider, type Api } from '../../src/api/ApiContext'
import type { CommentsApi, Thread } from '../../src/api/comments'
import { ApiFailure } from '../../src/api/errors'
import ThreadRedirect from '../../src/comments/ThreadRedirect'
import { fakeAccounts, fakeComments } from '../support/fakeApi'

const ID = '11111111-1111-4111-8111-111111111111'
const ASSEMBLY = 'GCF_000000001.1'

function thread(over: Partial<Thread> = {}): Thread {
  return {
    id: ID,
    assembly: ASSEMBLY,
    sequence: 'NC_000001.1',
    start: 2000,
    end: 2400,
    comment_count: 1,
    created_at: '2026-12-01T10:00:00Z',
    last_activity_at: '2026-12-02T10:00:00Z',
    comments: [],
    ...over,
  }
}

function Home() {
  const location = useLocation()
  const navigate = useNavigate()
  return (
    <>
      <output data-testid="home">{location.pathname + location.search}</output>
      <button
        type="button"
        onClick={() => {
          void navigate(-1)
        }}
      >
        back
      </button>
    </>
  )
}

function renderRedirect(path: string, getThread: CommentsApi['getThread'], entries: string[] = [path]) {
  const api: Api = {
    comments: fakeComments({ getThread }),
    accounts: fakeAccounts(),
    catalog: { listAssemblies: () => Promise.resolve([]), getJBrowseConfig: () => Promise.reject(new Error('unused')) },
  }
  return render(
    <ApiProvider api={api}>
      <SessionProvider>
        <MemoryRouter initialEntries={entries} initialIndex={entries.length - 1}>
          <Routes>
            <Route path="/t/:threadId" element={<ThreadRedirect />} />
            <Route path="/" element={<Home />} />
            <Route path="/before" element={<p>before page</p>} />
          </Routes>
        </MemoryRouter>
      </SessionProvider>
    </ApiProvider>,
  )
}

const hold = () => {
  let signal: AbortSignal | undefined
  const getThread = vi.fn((_id: string, s: AbortSignal) => {
    signal = s
    return new Promise<Thread>(() => undefined)
  })
  return { getThread, signal: () => signal }
}

describe('ThreadRedirect', () => {
  it('shows the opening status and title while loading', () => {
    const { getThread } = hold()
    renderRedirect(`/t/${ID}`, getThread)
    expect(screen.getByRole('status').textContent).toBe('Opening the thread…')
    expect(document.title).toBe('Opening thread · Genome Browser')
    expect(getThread).toHaveBeenCalledWith(ID, expect.any(AbortSignal))
  })

  it('redirects to the genome view with assembly, padded location and thread', async () => {
    renderRedirect(`/t/${ID}`, () => Promise.resolve(thread()))
    const home = await screen.findByTestId('home')
    const url = new URL(home.textContent, 'http://x')
    expect(url.pathname).toBe('/')
    expect(url.searchParams.get('assembly')).toBe(ASSEMBLY)
    expect(url.searchParams.get('thread')).toBe(ID)
    // 2000..2400 (0-based) padded by 400 each side: 1600..2800, shown 1-based.
    expect(url.searchParams.get('loc')).toBe('NC_000001.1:1601..2800')
  })

  it('clamps the padded start at the sequence start', async () => {
    renderRedirect(`/t/${ID}`, () => Promise.resolve(thread({ start: 10, end: 20 })))
    const url = new URL((await screen.findByTestId('home')).textContent, 'http://x')
    expect(url.searchParams.get('loc')).toMatch(/^NC_000001\.1:1\.\.\d+$/)
  })

  it('pads a 1 bp span to at least 1,000 bp', async () => {
    renderRedirect(`/t/${ID}`, () => Promise.resolve(thread({ start: 5000, end: 5001 })))
    const url = new URL((await screen.findByTestId('home')).textContent, 'http://x')
    const m = /^NC_000001\.1:(\d+)\.\.(\d+)$/.exec(url.searchParams.get('loc') ?? '')
    expect(m).not.toBeNull()
    expect(Number(m?.[2]) - Number(m?.[1]) + 1).toBeGreaterThanOrEqual(1000)
  })

  it('encodes a sequence name with special characters so it round-trips', async () => {
    renderRedirect(`/t/${ID}`, () => Promise.resolve(thread({ sequence: 'chr1&x=y', assembly: 'A&B' })))
    const url = new URL((await screen.findByTestId('home')).textContent, 'http://x')
    expect(url.searchParams.get('assembly')).toBe('A&B')
    expect(url.searchParams.get('thread')).toBe(ID)
    expect(url.searchParams.get('x')).toBeNull()
  })

  it('replaces the /t entry: Back goes to the page before it', async () => {
    renderRedirect(`/t/${ID}`, () => Promise.resolve(thread()), ['/before', `/t/${ID}`])
    await screen.findByTestId('home')
    await userEvent.click(screen.getByRole('button', { name: 'back' }))
    expect(await screen.findByText('before page')).toBeTruthy()
  })

  it('says the thread does not exist on 404, with a link back', async () => {
    renderRedirect(`/t/${ID}`, () => Promise.reject(new ApiFailure(404, 'nope', 'not_found')))
    expect(await screen.findByRole('heading', { level: 2, name: 'This thread does not exist.' })).toBeTruthy()
    expect(screen.getByRole('link', { name: 'Back to the genome view' }).getAttribute('href')).toBe('/')
    expect(document.title).toBe('Thread not found · Genome Browser')
    await userEvent.click(screen.getByRole('link', { name: 'Back to the genome view' }))
    expect((await screen.findByTestId('home')).textContent).toBe('/')
  })

  it('says the thread has been removed on 410', async () => {
    renderRedirect(`/t/${ID}`, () => Promise.reject(new ApiFailure(410, 'gone', 'gone')))
    expect(await screen.findByRole('heading', { level: 2, name: 'This thread has been removed.' })).toBeTruthy()
    expect(screen.getByRole('link', { name: 'Back to the genome view' })).toBeTruthy()
    expect(document.title).toBe('Thread not found · Genome Browser')
  })

  it.each(['not-a-uuid', '123', 'zzzzzzzz-1111-4111-8111-111111111111', `${ID}x`])(
    'a malformed id %s says not found and makes no request',
    (id) => {
      const getThread = vi.fn(() => Promise.resolve(thread()))
      renderRedirect(`/t/${id}`, getThread)
      // At once, on the first render: no "Opening the thread…" flash.
      expect(screen.getByRole('heading', { level: 2, name: 'This thread does not exist.' })).toBeTruthy()
      expect(screen.queryByRole('status')).toBeNull()
      expect(getThread).not.toHaveBeenCalled()
    },
  )

  it.each([
    ['a network failure (status 0)', new ApiFailure(0, 'offline')],
    ['a server error', new ApiFailure(500, 'boom')],
    ['a non-API error', new Error('weird')],
  ])('%s shows an alert with Retry, and Retry loads again and redirects', async (_name, error) => {
    const getThread = vi.fn<CommentsApi['getThread']>()
    getThread.mockRejectedValueOnce(error)
    getThread.mockResolvedValue(thread())
    renderRedirect(`/t/${ID}`, getThread)
    const alert = await screen.findByRole('alert')
    expect(alert.textContent).toContain('Could not load the thread.')
    expect(document.title).toBe('Thread · Genome Browser')
    expect(screen.queryByText('This thread does not exist.')).toBeNull()
    await userEvent.click(screen.getByRole('button', { name: 'Retry' }))
    const url = new URL((await screen.findByTestId('home')).textContent, 'http://x')
    expect(url.searchParams.get('thread')).toBe(ID)
    expect(getThread).toHaveBeenCalledTimes(2)
  })

  it('aborts the request when unmounted', () => {
    const { getThread, signal } = hold()
    const view = renderRedirect(`/t/${ID}`, getThread)
    expect(signal()?.aborted).toBe(false)
    view.unmount()
    expect(signal()?.aborted).toBe(true)
  })

  it('does not navigate after unmount when the thread arrives late', async () => {
    let resolve: (t: Thread) => void = () => undefined
    const getThread = () =>
      new Promise<Thread>((r) => {
        resolve = r
      })
    const view = renderRedirect(`/t/${ID}`, getThread)
    view.unmount()
    await act(async () => {
      resolve(thread())
      await Promise.resolve()
    })
    await waitFor(() => {
      expect(screen.queryByTestId('home')).toBeNull()
    })
  })
})
