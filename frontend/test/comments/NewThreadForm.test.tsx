// @vitest-environment jsdom
import { act, fireEvent, render, screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { StrictMode } from 'react'
import { Link, MemoryRouter, Route, Routes, useLocation } from 'react-router'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { SessionProvider } from '../../src/account/SessionContext'
import type { AccountsApi, Me } from '../../src/api/accounts'
import { ApiProvider, type Api } from '../../src/api/ApiContext'
import type { CommentsApi, Thread } from '../../src/api/comments'
import { ApiFailure } from '../../src/api/errors'
import type { DraftTarget } from '../../src/comments/bridge'
import { useComments } from '../../src/comments/CommentsContext'
import { keep, take, type Draft } from '../../src/comments/draftStore'
import { NewThreadForm } from '../../src/comments/NewThreadForm'
import { fakeAccounts, fakeComments } from '../support/fakeApi'
import { TestCommentsProvider } from '../support/commentsProvider'

const ACC = 'GCF_000000001.1'
const KEY = 'gb.comment-draft'
const ann: Me = { email: 'ann@example.org', display_name: 'Ann', created_at: '2026-03-05T23:30:00Z' }
const RANGE: DraftTarget = { kind: 'range', region: { refName: 'NC_000001.1', start: 1200, end: 1400 } }
const FEATURE: DraftTarget = {
  kind: 'feature',
  region: { refName: 'NC_000001.1', start: 600, end: 800 },
  claim: { annotationSetId: 'set-1', featureId: 'rna-XM_900001.1', part: 'exon' },
  featureName: 'orxA',
}
const OTHER: DraftTarget = { kind: 'range', region: { refName: 'NC_000002.1', start: 5, end: 9 } }
const SEQS = [
  { name: 'NC_000001.1', length: 5000, aliases: ['1', 'chr1'] },
  { name: 'NC_000002.1', length: 10_000, aliases: ['2'] },
]
const HERE = '/?assembly=GCF_000000001.1&loc=NC_000001.1%3A1201..1400'
const NOTICE = 'Post or cancel your comment first.'

const fail = (status: number, message = 'server says no', retryAfter?: number) =>
  new ApiFailure(status, message, undefined, retryAfter === undefined ? undefined : { retryAfter })

function newThread(id: string): Thread {
  return {
    id,
    assembly: ACC,
    sequence: 'NC_000001.1',
    start: 1200,
    end: 1400,
    comment_count: 1,
    created_at: '2026-12-01T10:00:00Z',
    last_activity_at: '2026-12-01T10:00:00Z',
    comments: [],
  }
}

let uuidCounter = 0
type Uuid = ReturnType<typeof crypto.randomUUID>
const uuid = (n: number) => `00000000-0000-4000-8000-${String(n).padStart(12, '0')}` as Uuid

beforeEach(() => {
  uuidCounter = 0
  sessionStorage.clear()
  vi.spyOn(crypto, 'randomUUID').mockImplementation(() => uuid(++uuidCounter))
})
afterEach(() => {
  vi.restoreAllMocks()
  sessionStorage.clear()
})

function Where() {
  const l = useLocation()
  return <output data-testid="where">{l.pathname + l.search}</output>
}

/** Buttons that start drafts, and the form for the current draft, like the panel. */
function Host({ onOpenThread }: { onOpenThread: (id: string) => void }) {
  const { draft, startDraft } = useComments()
  return (
    <>
      <button
        onClick={() => {
          startDraft(RANGE)
        }}
      >
        start range
      </button>
      <button
        onClick={() => {
          startDraft(FEATURE)
        }}
      >
        start feature
      </button>
      <button
        onClick={() => {
          startDraft(OTHER)
        }}
      >
        start other
      </button>
      {draft !== undefined && <NewThreadForm draft={draft} sequences={SEQS} onOpenThread={onOpenThread} />}
    </>
  )
}

function SignInPage() {
  const l = useLocation()
  const next = new URLSearchParams(l.search).get('next') ?? '/'
  return (
    <>
      <p>sign-in page</p>
      <output data-testid="notice">{(l.state as { notice?: string } | null)?.notice ?? ''}</output>
      <Link to={next}>back</Link>
    </>
  )
}

interface Options {
  comments?: Partial<CommentsApi>
  getSession?: AccountsApi['getSession']
  strict?: boolean
}

function setup(options: Options = {}) {
  const onOpenThread = vi.fn()
  const createThread = vi.fn<CommentsApi['createThread']>()
  const api: Api = {
    comments: fakeComments({ createThread, ...options.comments }),
    accounts: fakeAccounts({ getSession: options.getSession ?? (() => Promise.resolve(ann)) }),
    catalog: { listAssemblies: () => Promise.resolve([]), getJBrowseConfig: () => Promise.reject(new Error('unused')) },
  }
  const tree = (
    <ApiProvider api={api}>
      <SessionProvider>
        <MemoryRouter initialEntries={[HERE]}>
          <Where />
          <Routes>
            <Route
              path="/"
              element={
                <TestCommentsProvider accession={ACC}>
                  <Host onOpenThread={onOpenThread} />
                </TestCommentsProvider>
              }
            />
            <Route path="/signin" element={<SignInPage />} />
          </Routes>
        </MemoryRouter>
      </SessionProvider>
    </ApiProvider>
  )
  const utils = render(options.strict === true ? <StrictMode>{tree}</StrictMode> : tree)
  return { ...utils, onOpenThread, createThread, user: userEvent.setup() }
}

const textbox = () => screen.getByRole<HTMLTextAreaElement>('textbox', { name: 'Comment' })
const post = () => screen.getByRole<HTMLButtonElement>('button', { name: 'Post' })
const startButton = (name: string) => screen.findByRole('button', { name })

async function openSignedInForm(options: Options = {}) {
  const ctx = setup(options)
  await ctx.user.click(await startButton('start range'))
  await screen.findByRole('textbox', { name: 'Comment' })
  return ctx
}

function type(text: string) {
  fireEvent.change(textbox(), { target: { value: text } })
}

async function postAndSettle(user: ReturnType<typeof userEvent.setup>, calls: () => number, expected: number) {
  await user.click(post())
  await waitFor(() => {
    expect(calls()).toBe(expected)
  })
  await waitFor(() => {
    expect(post().disabled).toBe(false)
  })
}

describe('the form when signed in', () => {
  it('shows the 1-based location heading, an empty textbox and Post / Cancel', async () => {
    await openSignedInForm()
    expect(screen.getByRole('heading', { name: 'Comment on NC_000001.1:1,201..1,400' })).toBeTruthy()
    expect(textbox().value).toBe('')
    expect(post()).toBeTruthy()
    expect(screen.getByRole('button', { name: 'Cancel' })).toBeTruthy()
  })

  it('shows no form while the session is loading', async () => {
    const ctx = setup({ getSession: () => new Promise(() => undefined) })
    await ctx.user.click(screen.getByRole('button', { name: 'start range' }))
    expect(screen.queryByRole('textbox')).toBeNull()
    expect(screen.queryByRole('link', { name: 'Sign in to comment' })).toBeNull()
    expect(screen.getByText('Loading…').getAttribute('role')).toBe('status')
  })

  it('Cancel closes the draft without a request', async () => {
    const { user, createThread } = await openSignedInForm()
    type('half written')
    await user.click(screen.getByRole('button', { name: 'Cancel' }))
    expect(screen.queryByRole('textbox')).toBeNull()
    expect(createThread).not.toHaveBeenCalled()
  })

  it('sends a range thread with the body exactly as typed, 0-based coordinates and no feature context', async () => {
    const { user, createThread, onOpenThread } = await openSignedInForm()
    createThread.mockResolvedValue(newThread('thread-1'))
    const body = '  line one\n\ttabbed **md** <b>x</b>  \n\n'
    type(body)
    await user.click(post())
    await waitFor(() => {
      expect(onOpenThread).toHaveBeenCalledWith('thread-1')
    })
    expect(createThread).toHaveBeenCalledTimes(1)
    const [id, input] = createThread.mock.calls[0] ?? []
    expect(id).toBe(uuid(1))
    expect(input).toEqual({ assembly: ACC, sequence: 'NC_000001.1', start: 1200, end: 1400, body })
    expect(input).not.toHaveProperty('featureContext')
  })

  it('sends the claim of a feature draft as featureContext, over the part span', async () => {
    const ctx = setup()
    ctx.createThread.mockResolvedValue(newThread('t'))
    await ctx.user.click(await startButton('start feature'))
    await screen.findByRole('textbox')
    expect(screen.getByRole('heading', { name: 'Comment on NC_000001.1:601..800' })).toBeTruthy()
    type('about this exon')
    await ctx.user.click(post())
    await waitFor(() => {
      expect(ctx.createThread).toHaveBeenCalled()
    })
    expect(ctx.createThread.mock.calls[0]?.[1]).toEqual({
      assembly: ACC,
      sequence: 'NC_000001.1',
      start: 600,
      end: 800,
      body: 'about this exon',
      featureContext: { annotationSetId: 'set-1', featureId: 'rna-XM_900001.1', part: 'exon' },
    })
  })

  it('on success opens the new thread and closes the draft', async () => {
    const { user, createThread, onOpenThread } = await openSignedInForm()
    createThread.mockResolvedValue(newThread('made-by-server'))
    type('hello')
    await user.click(post())
    await waitFor(() => {
      expect(screen.queryByRole('textbox')).toBeNull()
    })
    expect(onOpenThread).toHaveBeenCalledTimes(1)
    expect(onOpenThread).toHaveBeenCalledWith('made-by-server')
  })

  describe('rules checked in the browser make no request', () => {
    it.each([
      ['', 'Write a comment.'],
      ['  \n\t ', 'Write a comment.'],
      ['a\u0000b', 'Do not use control characters.'],
      ['a'.repeat(10_001), 'Use at most 10,000 characters.'],
    ])('%j shows %s', async (body, message) => {
      const { user, createThread } = await openSignedInForm()
      type(body)
      await user.click(post())
      expect(screen.getByText(message)).toBeTruthy()
      expect(textbox().getAttribute('aria-invalid')).toBe('true')
      expect(textbox().getAttribute('aria-describedby')).toBeTruthy()
      expect(createThread).not.toHaveBeenCalled()
    })

    it('typing clears the message', async () => {
      const { user } = await openSignedInForm()
      await user.click(post())
      expect(screen.getByText('Write a comment.')).toBeTruthy()
      await user.type(textbox(), 'x')
      expect(screen.queryByText('Write a comment.')).toBeNull()
      expect(textbox().getAttribute('aria-invalid')).toBeNull()
    })

    it('a no-break-space body is not blank (Java strip keeps it) and is sent', async () => {
      const { user, createThread } = await openSignedInForm()
      createThread.mockResolvedValue(newThread('t'))
      type(' ')
      await user.click(post())
      await waitFor(() => {
        expect(createThread).toHaveBeenCalledTimes(1)
      })
      expect(createThread.mock.calls[0]?.[1].body).toBe(' ')
    })

    it('a rule error does not change the id of the next valid post', async () => {
      const { user, createThread } = await openSignedInForm()
      createThread.mockResolvedValue(newThread('t'))
      await user.click(post())
      type('ok now')
      await user.click(post())
      await waitFor(() => {
        expect(createThread).toHaveBeenCalled()
      })
      expect(createThread.mock.calls[0]?.[0]).toBe(uuid(1))
    })
  })

  describe('failures keep the draft and show a message', () => {
    it.each([
      [fail(0), 'Could not reach the server. Check your connection and try again.'],
      [fail(500), 'Could not reach the server. Check your connection and try again.'],
      [fail(503), 'The annotation for this feature is not available right now. Try again later.'],
      [fail(400, 'The feature has no such part.'), 'The feature has no such part.'],
      [fail(403), 'Something went wrong. Try again.'],
      [fail(404), 'Could not post. Try again.'],
      [fail(409), 'Could not post. Try again.'],
      [fail(410), 'This comment was removed.'],
      [fail(429, 'x', 120), 'You have posted many comments in the last hour. Try again in 2 minutes.'],
      [new Error('weird'), 'Something went wrong. Try again.'],
    ])('%s', async (error, message) => {
      const { user, createThread, onOpenThread } = await openSignedInForm()
      createThread.mockRejectedValue(error)
      type('keep me')
      await user.click(post())
      const alert = await screen.findByRole('alert')
      expect(alert.textContent).toBe(message)
      expect(textbox().value).toBe('keep me')
      expect(onOpenThread).not.toHaveBeenCalled()
      await waitFor(() => {
        expect(post().disabled).toBe(false)
      })
      expect(textbox().disabled).toBe(false)
    })

    it('renders a hostile 400 message as text only', async () => {
      const { user, createThread } = await openSignedInForm()
      const evil = '<img src=x onerror=alert(1)><script>alert(2)</script> https://evil.example'
      createThread.mockRejectedValue(fail(400, evil))
      type('x')
      await user.click(post())
      const alert = await screen.findByRole('alert')
      expect(alert.textContent).toBe(evil)
      expect(alert.querySelector('img, script, a')).toBeNull()
      expect(document.querySelector('img[src="x"]')).toBeNull()
    })

    it('the message is cleared by the next post attempt', async () => {
      const { user, createThread } = await openSignedInForm()
      createThread.mockRejectedValueOnce(fail(500)).mockResolvedValueOnce(newThread('t'))
      type('x')
      await user.click(post())
      await screen.findByRole('alert')
      await user.click(post())
      await waitFor(() => {
        expect(screen.queryByRole('alert')).toBeNull()
      })
    })
  })

  describe('thread id policy (idempotent create)', () => {
    it('re-sends the same id when the content is unchanged after failures', async () => {
      const { user, createThread } = await openSignedInForm()
      createThread.mockRejectedValueOnce(fail(0)).mockRejectedValueOnce(fail(500)).mockResolvedValueOnce(newThread('t'))
      type('same content')
      await postAndSettle(user, () => createThread.mock.calls.length, 1)
      await postAndSettle(user, () => createThread.mock.calls.length, 2)
      await user.click(post())
      await waitFor(() => {
        expect(createThread).toHaveBeenCalledTimes(3)
      })
      expect(createThread.mock.calls.map((c) => c[0])).toEqual([uuid(1), uuid(1), uuid(1)])
      expect(createThread.mock.calls.map((c) => c[1].body)).toEqual(['same content', 'same content', 'same content'])
    })

    it('keeps the id for 503 and 429 too when nothing changed', async () => {
      const { user, createThread } = await openSignedInForm()
      createThread
        .mockRejectedValueOnce(fail(503))
        .mockRejectedValueOnce(fail(429, 'x', 5))
        .mockResolvedValue(newThread('t'))
      type('x')
      await postAndSettle(user, () => createThread.mock.calls.length, 1)
      await postAndSettle(user, () => createThread.mock.calls.length, 2)
      await user.click(post())
      await waitFor(() => {
        expect(createThread).toHaveBeenCalledTimes(3)
      })
      expect(new Set(createThread.mock.calls.map((c) => c[0])).size).toBe(1)
    })

    it('assigns a new id once the content changes after a failure, then keeps it', async () => {
      const { user, createThread } = await openSignedInForm()
      createThread.mockRejectedValueOnce(fail(500)).mockRejectedValueOnce(fail(500)).mockResolvedValue(newThread('t'))
      type('first')
      await postAndSettle(user, () => createThread.mock.calls.length, 1)
      type('first, edited')
      await postAndSettle(user, () => createThread.mock.calls.length, 2)
      const [a, b] = createThread.mock.calls.map((c) => c[0])
      expect(a).toBe(uuid(1))
      expect(b).not.toBe(a)
      await user.click(post())
      await waitFor(() => {
        expect(createThread).toHaveBeenCalledTimes(3)
      })
      expect(createThread.mock.calls[2]?.[0]).toBe(b)
    })

    it('typing before any failure does not change the id', async () => {
      const { user, createThread } = await openSignedInForm()
      createThread.mockResolvedValue(newThread('t'))
      await user.type(textbox(), 'abc')
      await user.click(post())
      await waitFor(() => {
        expect(createThread).toHaveBeenCalled()
      })
      expect(createThread.mock.calls[0]?.[0]).toBe(uuid(1))
    })

    it.each([409, 410])('a new id right after a %i, without editing', async (status) => {
      const { user, createThread } = await openSignedInForm()
      createThread.mockRejectedValueOnce(fail(status)).mockResolvedValue(newThread('t'))
      type('x')
      await postAndSettle(user, () => createThread.mock.calls.length, 1)
      await user.click(post())
      await waitFor(() => {
        expect(createThread).toHaveBeenCalledTimes(2)
      })
      expect(createThread.mock.calls[0]?.[0]).toBe(uuid(1))
      expect(createThread.mock.calls[1]?.[0]).not.toBe(uuid(1))
    })

    it('a new draft after a failed one has its own id', async () => {
      const { user, createThread } = await openSignedInForm()
      createThread.mockRejectedValue(fail(500))
      type('x')
      await postAndSettle(user, () => createThread.mock.calls.length, 1)
      await user.click(screen.getByRole('button', { name: 'Cancel' }))
      await user.click(screen.getByRole('button', { name: 'start range' }))
      await screen.findByRole('textbox', { name: 'Comment' })
      expect(screen.queryByRole('alert')).toBeNull()
      type('y')
      await postAndSettle(user, () => createThread.mock.calls.length, 2)
      expect(createThread.mock.calls[1]?.[0]).not.toBe(createThread.mock.calls[0]?.[0])
    })
  })

  it('double submit: two quick submits make one request, and the form is disabled meanwhile', async () => {
    const { createThread, onOpenThread, user } = await openSignedInForm()
    let resolve: (t: Thread) => void = () => undefined
    createThread.mockReturnValue(
      new Promise<Thread>((r) => {
        resolve = r
      }),
    )
    type('x')
    const form = textbox().closest('form') as HTMLFormElement
    fireEvent.submit(form)
    fireEvent.submit(form)
    await user.click(post())
    expect(createThread).toHaveBeenCalledTimes(1)
    expect(post().disabled).toBe(true)
    expect(textbox().disabled).toBe(true)
    expect(form.getAttribute('aria-busy')).toBe('true')
    await act(async () => {
      resolve(newThread('done'))
      await Promise.resolve()
    })
    await waitFor(() => {
      expect(onOpenThread).toHaveBeenCalledTimes(1)
    })
    expect(createThread).toHaveBeenCalledTimes(1)
  })

  describe('a 401 while posting', () => {
    it('keeps the draft in the store, ends the session, goes to sign-in, and the text returns', async () => {
      const { user, createThread, onOpenThread } = await openSignedInForm()
      createThread.mockRejectedValue(fail(401, 'Not signed in'))
      type('precious text')
      await user.click(post())
      await screen.findByText('sign-in page')
      expect(onOpenThread).not.toHaveBeenCalled()
      expect(screen.getByTestId('where').textContent).toBe(`/signin?next=${encodeURIComponent(HERE)}`)
      expect(screen.getByTestId('notice').textContent).toBe('Your session has ended. Sign in again.')
      const stored = JSON.parse(sessionStorage.getItem(KEY) ?? 'null') as Draft
      expect(stored).toMatchObject({ accession: ACC, id: uuid(1), body: 'precious text', target: RANGE })

      await user.click(screen.getByRole('link', { name: 'back' }))
      expect(await screen.findByRole('heading', { name: 'Comment on NC_000001.1:1,201..1,400' })).toBeTruthy()
    })

    it('shows no error message of its own', async () => {
      const { user, createThread } = await openSignedInForm()
      createThread.mockRejectedValue(fail(401))
      type('x')
      await user.click(post())
      await screen.findByText('sign-in page')
      expect(screen.queryByRole('alert')).toBeNull()
    })
  })
})

describe('the form when signed out', () => {
  const anonymous = () => Promise.resolve(undefined)

  it('offers "Sign in to comment" instead of a form, with next= back to this page', async () => {
    const { user } = setup({ getSession: anonymous })
    await user.click(await startButton('start range'))
    const link = await screen.findByRole('link', { name: 'Sign in to comment' })
    expect(link.getAttribute('href')).toBe(`/signin?next=${encodeURIComponent(HERE)}`)
    expect(screen.queryByRole('textbox')).toBeNull()
    expect(screen.getByRole('heading', { name: 'Comment on NC_000001.1:1,201..1,400' })).toBeTruthy()
  })

  it('also when the session check failed (unknown)', async () => {
    const { user } = setup({ getSession: () => Promise.reject(new ApiFailure(0, 'down')) })
    await user.click(await startButton('start range'))
    expect(await screen.findByRole('link', { name: 'Sign in to comment' })).toBeTruthy()
  })

  it('following the link keeps the draft, and returning restores it', async () => {
    const { user } = setup({ getSession: anonymous })
    await user.click(await startButton('start feature'))
    await user.click(await screen.findByRole('link', { name: 'Sign in to comment' }))
    expect(await screen.findByText('sign-in page')).toBeTruthy()
    const stored = JSON.parse(sessionStorage.getItem(KEY) ?? 'null') as Draft
    expect(stored).toMatchObject({ accession: ACC, id: uuid(1), body: '', target: FEATURE })

    await user.click(screen.getByRole('link', { name: 'back' }))
    expect(await screen.findByRole('heading', { name: 'Comment on NC_000001.1:601..800' })).toBeTruthy()
    expect(screen.getByRole('link', { name: 'Sign in to comment' })).toBeTruthy()
    expect(sessionStorage.getItem(KEY)).toBeNull()
  })

  it('Cancel closes the sign-in prompt and keeps nothing', async () => {
    const { user } = setup({ getSession: anonymous })
    await user.click(await startButton('start range'))
    await screen.findByRole('link', { name: 'Sign in to comment' })
    await user.click(screen.getByRole('button', { name: 'Cancel' }))
    expect(screen.queryByRole('link', { name: 'Sign in to comment' })).toBeNull()
    expect(sessionStorage.getItem(KEY)).toBeNull()
  })

  it('a kept draft comes back as a form when the visitor returns signed in, with its text and id', async () => {
    keep({
      accession: ACC,
      target: RANGE,
      id: uuid(77),
      body: 'kept text',
      sequence: 'NC_000001.1',
      start: '1,201',
      end: '1,400',
    })
    const { user, createThread } = setup()
    await waitFor(() => {
      expect(textbox().value).toBe('kept text')
    })
    createThread.mockResolvedValue(newThread('t'))
    await user.click(post())
    await waitFor(() => {
      expect(createThread).toHaveBeenCalled()
    })
    expect(createThread.mock.calls[0]?.[0]).toBe(uuid(77))
    expect(createThread.mock.calls[0]?.[1].body).toBe('kept text')
  })

  it('a draft kept for another assembly is not restored and stays kept', async () => {
    keep({
      accession: 'GCF_000000002.1',
      target: RANGE,
      id: uuid(5),
      body: 'elsewhere',
      sequence: 'NC_000001.1',
      start: '1,201',
      end: '1,400',
    })
    setup()
    await startButton('start range')
    expect(screen.queryByRole('textbox')).toBeNull()
    expect(take('GCF_000000002.1')?.body).toBe('elsewhere')
  })

  it('restores a kept draft under StrictMode (effects run twice)', async () => {
    keep({
      accession: ACC,
      target: RANGE,
      id: uuid(9),
      body: 'strict',
      sequence: 'NC_000001.1',
      start: '1,201',
      end: '1,400',
    })
    setup({ strict: true })
    await waitFor(() => {
      expect(textbox().value).toBe('strict')
    })
    expect(sessionStorage.getItem(KEY)).toBeNull()
  })
})

describe('draft rules as the form shows them', () => {
  it('a non-empty draft blocks starting another and shows the notice; the draft is unchanged', async () => {
    const { user } = await openSignedInForm()
    type('work in progress')
    await user.click(screen.getByRole('button', { name: 'start other' }))
    expect(screen.getByText(NOTICE)).toBeTruthy()
    expect(screen.getByRole('heading', { name: 'Comment on NC_000001.1:1,201..1,400' })).toBeTruthy()
    expect(textbox().value).toBe('work in progress')
  })

  it('typing clears the notice', async () => {
    const { user } = await openSignedInForm()
    type('wip')
    await user.click(screen.getByRole('button', { name: 'start other' }))
    await screen.findByText(NOTICE)
    await user.type(textbox(), '!')
    expect(screen.queryByText(NOTICE)).toBeNull()
  })

  it('an empty draft is replaced by the new target with a new id', async () => {
    const { user, createThread } = await openSignedInForm()
    createThread.mockResolvedValue(newThread('t'))
    await user.click(screen.getByRole('button', { name: 'start other' }))
    expect(screen.queryByText(NOTICE)).toBeNull()
    expect(screen.getByRole('heading', { name: 'Comment on NC_000002.1:6..9' })).toBeTruthy()
    type('x')
    await user.click(post())
    await waitFor(() => {
      expect(createThread).toHaveBeenCalled()
    })
    expect(createThread.mock.calls[0]?.[0]).toBe(uuid(2))
    expect(createThread.mock.calls[0]?.[1]).toMatchObject({ sequence: 'NC_000002.1', start: 5, end: 9 })
  })

  it('a whitespace-only draft counts as empty and is replaced', async () => {
    const { user } = await openSignedInForm()
    type('  \n ')
    await user.click(screen.getByRole('button', { name: 'start other' }))
    expect(screen.queryByText(NOTICE)).toBeNull()
    expect(screen.getByRole('heading', { name: 'Comment on NC_000002.1:6..9' })).toBeTruthy()
  })

  it('after Cancel a new draft can start and the notice is gone', async () => {
    const { user } = await openSignedInForm()
    type('wip')
    await user.click(screen.getByRole('button', { name: 'start other' }))
    await user.click(screen.getByRole('button', { name: 'Cancel' }))
    expect(screen.queryByText(NOTICE)).toBeNull()
    await user.click(screen.getByRole('button', { name: 'start other' }))
    expect(screen.getByRole('heading', { name: 'Comment on NC_000002.1:6..9' })).toBeTruthy()
    expect(textbox().value).toBe('')
  })
})

describe('focus', () => {
  it('the textarea is focused when the signed-in form opens', async () => {
    await openSignedInForm()
    await waitFor(() => {
      expect(document.activeElement).toBe(textbox())
    })
  })

  it('after a client rule error focus is on the textarea, which points at the error', async () => {
    const { user } = await openSignedInForm()
    ;(document.activeElement as HTMLElement).blur()
    await user.click(post())
    expect(document.activeElement).toBe(textbox())
    const describedBy = textbox().getAttribute('aria-describedby') ?? ''
    expect(document.getElementById(describedBy)?.textContent).toBe('Write a comment.')
  })

  it('after a server error the alert is focused (it is focusable but not a tab stop)', async () => {
    const { user, createThread } = await openSignedInForm()
    createThread.mockRejectedValue(fail(500))
    type('x')
    await user.click(post())
    const alert = await screen.findByRole('alert')
    await waitFor(() => {
      expect(document.activeElement).toBe(alert)
    })
    expect(alert.getAttribute('tabindex')).toBe('-1')
  })

  it.each([fail(0), fail(400, 'bad'), fail(409), fail(429, 'x', 3), fail(503)])(
    'focus is never left on a disabled element after a failed submit (%s)',
    async (error) => {
      const { user, createThread } = await openSignedInForm()
      createThread.mockRejectedValue(error)
      type('x')
      await user.click(post())
      await screen.findByRole('alert')
      await waitFor(() => {
        expect(post().disabled).toBe(false)
      })
      const active = document.activeElement as HTMLElement
      expect(active).not.toBe(document.body)
      expect((active as HTMLButtonElement | HTMLTextAreaElement).disabled).toBeFalsy()
    },
  )

  it('a second failure moves focus to the alert again', async () => {
    const { user, createThread } = await openSignedInForm()
    createThread.mockRejectedValue(fail(500))
    type('x')
    await postAndSettle(user, () => createThread.mock.calls.length, 1)
    textbox().focus()
    await postAndSettle(user, () => createThread.mock.calls.length, 2)
    await waitFor(() => {
      expect(document.activeElement).toBe(screen.getByRole('alert'))
    })
  })
})

describe('the form closing while a post is pending', () => {
  it('a late success after unmount calls neither onOpenThread nor changes the URL', async () => {
    const { user, createThread, onOpenThread, unmount } = await openSignedInForm()
    let resolve: (t: Thread) => void = () => undefined
    createThread.mockReturnValue(
      new Promise<Thread>((r) => {
        resolve = r
      }),
    )
    type('x')
    await user.click(post())
    expect(createThread).toHaveBeenCalledTimes(1)
    unmount()
    await act(async () => {
      resolve(newThread('late'))
      await Promise.resolve()
    })
    expect(onOpenThread).not.toHaveBeenCalled()
  })
})

describe('the session-loading branch', () => {
  it('still shows the heading', async () => {
    const ctx = setup({ getSession: () => new Promise(() => undefined) })
    await ctx.user.click(screen.getByRole('button', { name: 'start range' }))
    expect(screen.getByRole('heading', { name: 'Comment on NC_000001.1:1,201..1,400' })).toBeTruthy()
    expect(screen.queryByRole('textbox')).toBeNull()
  })
})

describe('the claim line of a feature draft', () => {
  it('shows part, GFF id and 1-based location, and no server label', async () => {
    const ctx = setup()
    await ctx.user.click(await startButton('start feature'))
    await screen.findByRole('textbox', { name: 'Comment' })
    expect(document.querySelector('.new-thread-claim')?.textContent).toBe(
      'exon · rna-XM_900001.1 · NC_000001.1:601..800',
    )
    // The frontend builds no label: the numbered label (D37) comes from the server after posting.
    expect(screen.queryByText(/ of transcript /)).toBeNull()
    expect(screen.queryByText(/\(gene /)).toBeNull()
  })

  it('a range draft has no claim line', async () => {
    const ctx = setup()
    await ctx.user.click(await startButton('start range'))
    await screen.findByRole('textbox', { name: 'Comment' })
    expect(document.querySelector('.new-thread-claim')).toBeNull()
  })

  it('shows the claim as text, not markup', async () => {
    const ctx = setup()
    const tricky: DraftTarget = {
      kind: 'feature',
      region: { refName: 'NC_000001.1', start: 0, end: 5 },
      claim: { annotationSetId: 'set-1', featureId: '<img src=x onerror=alert(1)>', part: 'gene' },
    }
    function Starter() {
      const { startDraft } = useComments()
      return (
        <button
          onClick={() => {
            startDraft(tricky)
          }}
        >
          start tricky
        </button>
      )
    }
    ctx.rerender(
      <ApiProvider
        api={{
          comments: fakeComments({}),
          accounts: fakeAccounts({ getSession: () => Promise.resolve(ann) }),
          catalog: {
            listAssemblies: () => Promise.resolve([]),
            getJBrowseConfig: () => Promise.reject(new Error('x')),
          },
        }}
      >
        <SessionProvider>
          <MemoryRouter initialEntries={[HERE]}>
            <TestCommentsProvider accession={ACC}>
              <Starter />
              <Host onOpenThread={vi.fn()} />
            </TestCommentsProvider>
          </MemoryRouter>
        </SessionProvider>
      </ApiProvider>,
    )
    await ctx.user.click(await startButton('start tricky'))
    await screen.findByRole('textbox', { name: 'Comment' })
    expect(document.querySelector('.new-thread-claim')?.textContent).toBe(
      'gene · <img src=x onerror=alert(1)> · NC_000001.1:1..5',
    )
    expect(document.querySelector('.new-thread-claim img')).toBeNull()
  })
})
