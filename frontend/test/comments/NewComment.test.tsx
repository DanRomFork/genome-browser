// @vitest-environment jsdom
import { fireEvent, render, screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { MemoryRouter } from 'react-router'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { SessionProvider } from '../../src/account/SessionContext'
import { ApiProvider, type Api } from '../../src/api/ApiContext'
import type { CommentsApi, Thread } from '../../src/api/comments'
import { ApiFailure } from '../../src/api/errors'
import type { DraftTarget } from '../../src/comments/bridge'
import { useComments } from '../../src/comments/CommentsContext'
import { CommentsPanel } from '../../src/comments/CommentsPanel'
import { keep, take } from '../../src/comments/draftStore'
import { TestCommentsProvider } from '../support/commentsProvider'
import { fakeAccounts, fakeComments } from '../support/fakeApi'

const ACC = 'GCF_000000001.1'
const SEQS = [
  { name: 'NC_000001.1', length: 5000, aliases: ['1', 'chr1'] },
  { name: 'NC_000002.1', length: 10_000, aliases: ['2'] },
]
const ann = { email: 'ann@example.org', display_name: 'Ann', created_at: '2026-03-05T23:30:00Z' }
const RUBBER: DraftTarget = { kind: 'range', region: { refName: 'NC_000001.1', start: 1200, end: 1400 } }
const FEATURE: DraftTarget = {
  kind: 'feature',
  region: { refName: 'NC_000001.1', start: 600, end: 800 },
  claim: { annotationSetId: 'set-1', featureId: 'rna-XM_900001.1', part: 'exon' },
}
const MALFORMED = 'Enter a location like NC_000001.1:1,201..1,400.'

let counter = 0
type Uuid = ReturnType<typeof crypto.randomUUID>
const uuid = (n: number) => `00000000-0000-4000-8000-${String(n).padStart(12, '0')}` as Uuid

beforeEach(() => {
  counter = 0
  sessionStorage.clear()
  vi.spyOn(crypto, 'randomUUID').mockImplementation(() => uuid(++counter))
})
afterEach(() => {
  vi.restoreAllMocks()
  sessionStorage.clear()
})

function thread(id: string): Thread {
  return {
    id,
    assembly: ACC,
    sequence: 'NC_000001.1',
    start: 0,
    end: 1,
    comment_count: 1,
    created_at: '2026-12-01T10:00:00Z',
    last_activity_at: '2026-12-01T10:00:00Z',
    comments: [],
  }
}

function Starters() {
  const { startDraft } = useComments()
  return (
    <>
      <button
        onClick={() => {
          startDraft(RUBBER)
        }}
      >
        start rubber band
      </button>
      <button
        onClick={() => {
          startDraft(FEATURE)
        }}
      >
        start feature
      </button>
    </>
  )
}

function setup(options: { threadId?: string; signedIn?: boolean; comments?: Partial<CommentsApi> } = {}) {
  const onOpenThread = vi.fn()
  const createThread = vi.fn<CommentsApi['createThread']>()
  const api: Api = {
    comments: fakeComments({
      createThread,
      getThread: () => new Promise<never>(() => undefined),
      ...options.comments,
    }),
    accounts: fakeAccounts({
      getSession: () => Promise.resolve(options.signedIn === false ? undefined : ann),
    }),
    catalog: { listAssemblies: () => Promise.resolve([]), getJBrowseConfig: () => Promise.reject(new Error('unused')) },
  }
  render(
    <ApiProvider api={api}>
      <SessionProvider>
        <MemoryRouter>
          <TestCommentsProvider accession={ACC}>
            <Starters />
            <CommentsPanel
              threadId={options.threadId}
              accession={ACC}
              sequences={SEQS}
              region={{ refName: 'NC_000001.1', start: 0, end: 5000 }}
              focusHeading={false}
              onFocused={() => undefined}
              onOpenThread={onOpenThread}
              onClose={() => undefined}
              onShow={() => undefined}
            />
          </TestCommentsProvider>
        </MemoryRouter>
      </SessionProvider>
    </ApiProvider>,
  )
  return { onOpenThread, createThread, user: userEvent.setup() }
}

const newCommentButton = () => screen.queryByRole('button', { name: /^New comment/ })
const locationBox = () => screen.getByRole<HTMLInputElement>('textbox', { name: 'Location' })
const bodyBox = () => screen.getByRole<HTMLTextAreaElement>('textbox', { name: 'Comment' })
const post = () => screen.getByRole<HTMLButtonElement>('button', { name: 'Post' })
const typeLocation = (text: string) => {
  fireEvent.change(locationBox(), { target: { value: text } })
}
const typeBody = (text: string) => {
  fireEvent.change(bodyBox(), { target: { value: text } })
}

async function openEmptyForm(options: Parameters<typeof setup>[0] = {}) {
  const ctx = setup(options)
  await ctx.user.click(await screen.findByRole('button', { name: /^New comment/ }))
  await screen.findByRole('textbox', { name: 'Location' })
  return ctx
}

describe('the New comment button', () => {
  it('is named "New comment…" with a real ellipsis', async () => {
    setup()
    expect(await screen.findByRole('button', { name: 'New comment…' })).toBeTruthy()
  })

  it('shows above the in-view list when no draft is open', async () => {
    setup()
    const button = await screen.findByRole('button', { name: /^New comment/ })
    const list = document.querySelector('.in-view-list, [aria-label="Comments in view"], ul')
    const aside = screen.getByRole('complementary', { name: 'Comments' })
    expect(aside.contains(button)).toBe(true)
    // Document order: the button comes before anything the list renders.
    if (list) expect(button.compareDocumentPosition(list) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy()
  })

  it('shows above an open thread too', async () => {
    setup({ threadId: '11111111-1111-4111-8111-111111111111' })
    expect(await screen.findByRole('button', { name: /^New comment/ })).toBeTruthy()
  })

  it('is gone while a draft is open and back after Cancel', async () => {
    const { user } = setup()
    await user.click(await screen.findByRole('button', { name: 'start rubber band' }))
    await screen.findByRole('textbox', { name: 'Comment' })
    expect(newCommentButton()).toBeNull()
    await user.click(screen.getByRole('button', { name: 'Cancel' }))
    expect(newCommentButton()).toBeTruthy()
  })

  it('opens an empty form headed "New comment" with focus on Location', async () => {
    await openEmptyForm()
    expect(screen.getByRole('heading', { name: 'New comment' })).toBeTruthy()
    expect(locationBox().value).toBe('')
    expect(bodyBox().value).toBe('')
    expect(newCommentButton()).toBeNull()
    await waitFor(() => {
      expect(document.activeElement).toBe(locationBox())
    })
  })

  it('opens the form over an open thread, with the thread waiting', async () => {
    await openEmptyForm({ threadId: '11111111-1111-4111-8111-111111111111' })
    expect(screen.getByRole('heading', { name: 'New comment' })).toBeTruthy()
  })

  it('a signed-out visitor gets the sign-in prompt, not a form', async () => {
    const { user } = setup({ signedIn: false })
    await user.click(await screen.findByRole('button', { name: /^New comment/ }))
    expect(await screen.findByRole('link', { name: 'Sign in to comment' })).toBeTruthy()
    expect(screen.queryByRole('textbox', { name: 'Location' })).toBeNull()
  })
})

describe('the Location field', () => {
  it('a rubber-band draft shows the exact range in the field, with focus on the comment', async () => {
    const { user } = setup()
    await user.click(await screen.findByRole('button', { name: 'start rubber band' }))
    await screen.findByRole('textbox', { name: 'Comment' })
    expect(locationBox().value).toBe('NC_000001.1:1,201..1,400')
    expect(screen.getByRole('heading', { name: 'Comment on NC_000001.1:1,201..1,400' })).toBeTruthy()
    await waitFor(() => {
      expect(document.activeElement).toBe(bodyBox())
    })
  })

  it('a feature draft has no Location field', async () => {
    const { user } = setup()
    await user.click(await screen.findByRole('button', { name: 'start feature' }))
    await screen.findByRole('textbox', { name: 'Comment' })
    expect(screen.queryByRole('textbox', { name: 'Location' })).toBeNull()
    expect(screen.getByRole('heading', { name: 'Comment on NC_000001.1:601..800' })).toBeTruthy()
  })

  it('the heading follows what is typed and falls back to "New comment" when it is not valid', async () => {
    await openEmptyForm()
    typeLocation('chr1:1,201-1,400')
    expect(screen.getByRole('heading', { name: 'Comment on NC_000001.1:1,201..1,400' })).toBeTruthy()
    typeLocation('2:5')
    expect(screen.getByRole('heading', { name: 'Comment on NC_000002.1:5..5' })).toBeTruthy()
    typeLocation('2:5..')
    expect(screen.getByRole('heading', { name: 'New comment' })).toBeTruthy()
    typeLocation('NC_000001.1:1..9999')
    expect(screen.getByRole('heading', { name: 'New comment' })).toBeTruthy()
  })

  it('editing a prefilled location changes the heading', async () => {
    const { user } = setup()
    await user.click(await screen.findByRole('button', { name: 'start rubber band' }))
    await screen.findByRole('textbox', { name: 'Location' })
    typeLocation('NC_000002.1:10..20')
    expect(screen.getByRole('heading', { name: 'Comment on NC_000002.1:10..20' })).toBeTruthy()
  })

  it('does not take focus back while typing', async () => {
    const { user } = await openEmptyForm()
    await user.click(bodyBox())
    typeLocation('1:1..2')
    expect(document.activeElement).toBe(bodyBox())
  })
})

describe('a bad location', () => {
  it.each([
    ['', MALFORMED],
    ['NC_000001.1', MALFORMED],
    ['NC_000001.1:abc', MALFORMED],
    ['chrZ:1..10', 'There is no sequence named chrZ in this assembly.'],
    ['NC_000001.1:0..10', 'Positions start at 1.'],
    ['NC_000001.1:20..10', 'The start must not be after the end.'],
    ['NC_000001.1:1..5001', 'NC_000001.1 is 5,000 bp long.'],
    ['2:1..10001', 'NC_000002.1 is 10,000 bp long.'],
  ])('%j shows "%s" and makes no request', async (text, message) => {
    const { user, createThread } = await openEmptyForm()
    typeLocation(text)
    typeBody('a fine comment')
    await user.click(post())
    expect(screen.getByText(message)).toBeTruthy()
    expect(locationBox().getAttribute('aria-invalid')).toBe('true')
    const describedBy = locationBox().getAttribute('aria-describedby') ?? ''
    expect(describedBy).not.toBe('')
    expect(document.getElementById(describedBy)?.textContent).toBe(message)
    expect(document.activeElement).toBe(locationBox())
    expect(bodyBox().getAttribute('aria-invalid')).toBeNull()
    expect(createThread).not.toHaveBeenCalled()
  })

  it('a new draft replacing the form starts clean: the old location error does not carry over', async () => {
    const { user, createThread } = await openEmptyForm()
    typeLocation('chrZ:1..10')
    await user.click(post())
    expect(screen.getByText('There is no sequence named chrZ in this assembly.')).toBeTruthy()
    // The body is empty, so a rubber band may replace this draft.
    await user.click(screen.getByRole('button', { name: 'start rubber band' }))
    await waitFor(() => {
      expect(screen.queryByText('There is no sequence named chrZ in this assembly.')).toBeNull()
    })
    expect(locationBox().getAttribute('aria-invalid')).toBeNull()
    expect(createThread).not.toHaveBeenCalled()
  })

  it('the location is checked before the body: it takes focus and nothing is sent', async () => {
    const { user, createThread } = await openEmptyForm()
    typeLocation('nowhere')
    await user.click(post())
    expect(screen.getByText(MALFORMED)).toBeTruthy()
    // The body message may show alongside; the location is what takes focus.
    expect(document.activeElement).toBe(locationBox())
    expect(createThread).not.toHaveBeenCalled()
  })

  it('a good location with an empty body shows the body message and focuses the comment', async () => {
    const { user, createThread } = await openEmptyForm()
    typeLocation('1:5..9')
    await user.click(post())
    expect(screen.getByText('Write a comment.')).toBeTruthy()
    expect(locationBox().getAttribute('aria-invalid')).toBeNull()
    expect(document.activeElement).toBe(bodyBox())
    expect(createThread).not.toHaveBeenCalled()
  })

  it('typing in the field clears its message', async () => {
    const { user } = await openEmptyForm()
    typeLocation('x')
    typeBody('hello')
    await user.click(post())
    expect(screen.getByText(MALFORMED)).toBeTruthy()
    await user.type(locationBox(), 'y')
    expect(screen.queryByText(MALFORMED)).toBeNull()
    expect(locationBox().getAttribute('aria-invalid')).toBeNull()
    expect(locationBox().getAttribute('aria-describedby')).toBeNull()
  })

  it('fixing it and posting again works, with the first id', async () => {
    const { user, createThread, onOpenThread } = await openEmptyForm()
    createThread.mockResolvedValue(thread('t-1'))
    typeLocation('1:1..99999')
    typeBody('hello')
    await user.click(post())
    expect(createThread).not.toHaveBeenCalled()
    typeLocation('1:1..99')
    await user.click(post())
    await waitFor(() => {
      expect(onOpenThread).toHaveBeenCalledWith('t-1')
    })
    // A client-side rejection is not a failed attempt: nothing was sent, so the id is not retired.
    expect(createThread.mock.calls[0]?.[0]).toBe(uuid(1))
  })

  it('shows the message as text, not markup', async () => {
    const { user } = await openEmptyForm()
    typeLocation('<img src=x onerror=alert(1)>:1..2')
    typeBody('hello')
    await user.click(post())
    expect(screen.getByText('There is no sequence named <img src=x onerror=alert(1)> in this assembly.')).toBeTruthy()
    expect(document.querySelector('aside img')).toBeNull()
  })
})

describe('posting a typed location', () => {
  it('sends the resolved region: canonical name, 0-based half-open, body as typed', async () => {
    const { user, createThread, onOpenThread } = await openEmptyForm()
    createThread.mockResolvedValue(thread('made'))
    typeLocation('  chr1:1,201..1,400 ')
    typeBody('about here')
    await user.click(post())
    await waitFor(() => {
      expect(onOpenThread).toHaveBeenCalledWith('made')
    })
    expect(createThread).toHaveBeenCalledTimes(1)
    const [id, input] = createThread.mock.calls[0] ?? []
    expect(id).toBe(uuid(1))
    expect(input).toEqual({ assembly: ACC, sequence: 'NC_000001.1', start: 1200, end: 1400, body: 'about here' })
    expect(input).not.toHaveProperty('featureContext')
  })

  it('a single position is a one-base thread', async () => {
    const { user, createThread } = await openEmptyForm()
    createThread.mockResolvedValue(thread('t'))
    typeLocation('NC_000002.1:5,000')
    typeBody('one base')
    await user.click(post())
    await waitFor(() => {
      expect(createThread).toHaveBeenCalled()
    })
    expect(createThread.mock.calls[0]?.[1]).toMatchObject({ sequence: 'NC_000002.1', start: 4999, end: 5000 })
  })

  it('the last base of the sequence is accepted', async () => {
    const { user, createThread } = await openEmptyForm()
    createThread.mockResolvedValue(thread('t'))
    typeLocation('NC_000001.1:4,990..5,000')
    typeBody('end')
    await user.click(post())
    await waitFor(() => {
      expect(createThread).toHaveBeenCalled()
    })
    expect(createThread.mock.calls[0]?.[1]).toMatchObject({ start: 4989, end: 5000 })
  })

  it('a rubber-band draft posts its exact region when the field is left alone', async () => {
    const { user, createThread } = setup()
    createThread.mockResolvedValue(thread('t'))
    await user.click(await screen.findByRole('button', { name: 'start rubber band' }))
    await screen.findByRole('textbox', { name: 'Comment' })
    typeBody('x')
    await user.click(post())
    await waitFor(() => {
      expect(createThread).toHaveBeenCalled()
    })
    expect(createThread.mock.calls[0]?.[1]).toMatchObject({ sequence: 'NC_000001.1', start: 1200, end: 1400 })
  })

  it('a rubber-band draft posts the edited location, not the original region', async () => {
    const { user, createThread } = setup()
    createThread.mockResolvedValue(thread('t'))
    await user.click(await screen.findByRole('button', { name: 'start rubber band' }))
    await screen.findByRole('textbox', { name: 'Location' })
    typeLocation('2:100..200')
    typeBody('x')
    await user.click(post())
    await waitFor(() => {
      expect(createThread).toHaveBeenCalled()
    })
    expect(createThread.mock.calls[0]?.[1]).toMatchObject({ sequence: 'NC_000002.1', start: 99, end: 200 })
  })

  it('a successful post closes the form and the New comment button returns', async () => {
    const { user, createThread } = await openEmptyForm()
    createThread.mockResolvedValue(thread('t'))
    typeLocation('1:1..9')
    typeBody('x')
    await user.click(post())
    await waitFor(() => {
      expect(screen.queryByRole('textbox', { name: 'Location' })).toBeNull()
    })
    expect(newCommentButton()).toBeTruthy()
  })

  it('Cancel makes no request and forgets the typed location', async () => {
    const { user, createThread } = await openEmptyForm()
    typeLocation('1:1..9')
    typeBody('x')
    await user.click(screen.getByRole('button', { name: 'Cancel' }))
    expect(createThread).not.toHaveBeenCalled()
    await user.click(screen.getByRole('button', { name: /^New comment/ }))
    expect(locationBox().value).toBe('')
  })
})

describe('the request id', () => {
  async function fillAndFailOnce(error: ApiFailure) {
    const ctx = await openEmptyForm()
    ctx.createThread.mockRejectedValue(error)
    typeLocation('1:1..9')
    typeBody('same text')
    await ctx.user.click(post())
    await screen.findByRole('alert')
    await waitFor(() => {
      expect(post().disabled).toBe(false)
    })
    return ctx
  }

  it('the same location and body are re-sent with the same id', async () => {
    const { user, createThread } = await fillAndFailOnce(new ApiFailure(0, 'down'))
    await user.click(post())
    await waitFor(() => {
      expect(createThread).toHaveBeenCalledTimes(2)
    })
    expect(createThread.mock.calls[1]?.[0]).toBe(createThread.mock.calls[0]?.[0])
    expect(createThread.mock.calls[1]?.[1]).toEqual(createThread.mock.calls[0]?.[1])
  })

  it('a changed location after a failure gets a new id and the new region', async () => {
    const { user, createThread } = await fillAndFailOnce(new ApiFailure(503, 'later'))
    typeLocation('1:1..10')
    await user.click(post())
    await waitFor(() => {
      expect(createThread).toHaveBeenCalledTimes(2)
    })
    expect(createThread.mock.calls[1]?.[0]).not.toBe(createThread.mock.calls[0]?.[0])
    expect(createThread.mock.calls[0]?.[1]).toMatchObject({ start: 0, end: 9 })
    expect(createThread.mock.calls[1]?.[1]).toMatchObject({ start: 0, end: 10 })
  })

  it('after the new id is used, a further failure and the same content re-send that id again', async () => {
    const { user, createThread } = await fillAndFailOnce(new ApiFailure(0, 'down'))
    typeLocation('1:1..10')
    await user.click(post())
    await waitFor(() => {
      expect(createThread).toHaveBeenCalledTimes(2)
    })
    await waitFor(() => {
      expect(post().disabled).toBe(false)
    })
    await user.click(post())
    await waitFor(() => {
      expect(createThread).toHaveBeenCalledTimes(3)
    })
    expect(createThread.mock.calls[2]?.[0]).toBe(createThread.mock.calls[1]?.[0])
  })

  it('a location change before any failure keeps the id', async () => {
    const { user, createThread } = await openEmptyForm()
    createThread.mockResolvedValue(thread('t'))
    typeLocation('1:1..9')
    typeLocation('1:1..12')
    typeBody('x')
    await user.click(post())
    await waitFor(() => {
      expect(createThread).toHaveBeenCalled()
    })
    expect(createThread.mock.calls[0]?.[0]).toBe(uuid(1))
  })
})

describe('a draft kept across a sign-in', () => {
  it('keeps the typed location after a 401 and restores it', async () => {
    const { user, createThread } = await openEmptyForm()
    createThread.mockRejectedValue(new ApiFailure(401, 'no session'))
    typeLocation('chr1:10..20')
    typeBody('typed while the session ended')
    await user.click(post())
    await waitFor(() => {
      expect(take(ACC)).toMatchObject({ location: 'chr1:10..20', body: 'typed while the session ended' })
    })
  })

  it('a stored draft with typed text and no region comes back as it was', async () => {
    keep({ accession: ACC, target: { kind: 'range' }, id: uuid(50), body: 'half', location: 'chr1:5..' })
    setup()
    await waitFor(() => {
      expect(bodyBox().value).toBe('half')
    })
    expect(locationBox().value).toBe('chr1:5..')
    expect(screen.getByRole('heading', { name: 'New comment' })).toBeTruthy()
  })

  it('a restored draft with a complete location can post it', async () => {
    keep({ accession: ACC, target: { kind: 'range' }, id: uuid(51), body: 'ok', location: '2:1..5' })
    const { user, createThread } = setup()
    createThread.mockResolvedValue(thread('t'))
    await waitFor(() => {
      expect(bodyBox().value).toBe('ok')
    })
    await user.click(post())
    await waitFor(() => {
      expect(createThread).toHaveBeenCalled()
    })
    expect(createThread.mock.calls[0]?.[0]).toBe(uuid(51))
    expect(createThread.mock.calls[0]?.[1]).toMatchObject({ sequence: 'NC_000002.1', start: 0, end: 5 })
  })
})
