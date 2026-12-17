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
  { name: 'NW_000001.1', length: 900, aliases: ['scaf1'] },
  { name: 'NW_000002.1', length: 800, aliases: [] },
]
const ann = { email: 'ann@example.org', display_name: 'Ann', created_at: '2026-03-05T23:30:00Z' }
const RUBBER: DraftTarget = { kind: 'range', region: { refName: 'NC_000001.1', start: 1200, end: 1400 } }
const FEATURE: DraftTarget = {
  kind: 'feature',
  region: { refName: 'NC_000001.1', start: 600, end: 800 },
  claim: { annotationSetId: 'set-1', featureId: 'rna-XM_900001.1', part: 'exon' },
}
const WHOLE = 'Enter a whole number, like 1,201.'
const CHOOSE = 'Choose a sequence.'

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
const sequenceBox = () => screen.getByRole<HTMLSelectElement>('combobox', { name: 'Sequence' })
const startBox = () => screen.getByRole<HTMLInputElement>('textbox', { name: 'Start' })
const endBox = () => screen.getByRole<HTMLInputElement>('textbox', { name: 'End' })
const bodyBox = () => screen.getByRole<HTMLTextAreaElement>('textbox', { name: 'Comment' })
const post = () => screen.getByRole<HTMLButtonElement>('button', { name: 'Post' })
const chooseSequence = (name: string) => {
  fireEvent.change(sequenceBox(), { target: { value: name } })
}
const typeStart = (text: string) => {
  fireEvent.change(startBox(), { target: { value: text } })
}
const typeEnd = (text: string) => {
  fireEvent.change(endBox(), { target: { value: text } })
}
const fill = (sequence: string, start: string, end: string) => {
  chooseSequence(sequence)
  typeStart(start)
  typeEnd(end)
}
const typeBody = (text: string) => {
  fireEvent.change(bodyBox(), { target: { value: text } })
}

async function openEmptyForm(options: Parameters<typeof setup>[0] = {}) {
  const ctx = setup(options)
  await ctx.user.click(await screen.findByRole('button', { name: /^New comment/ }))
  await screen.findByRole('combobox', { name: 'Sequence' })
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

  it('opens an empty form headed "New comment" with focus on Sequence', async () => {
    await openEmptyForm()
    expect(screen.getByRole('heading', { name: 'New comment' })).toBeTruthy()
    expect(sequenceBox().value).toBe('')
    expect(startBox().value).toBe('')
    expect(endBox().value).toBe('')
    expect(bodyBox().value).toBe('')
    expect(newCommentButton()).toBeNull()
    await waitFor(() => {
      expect(document.activeElement).toBe(sequenceBox())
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
    expect(screen.queryByRole('combobox', { name: 'Sequence' })).toBeNull()
    expect(screen.queryByRole('textbox', { name: 'Start' })).toBeNull()
  })
})

describe('the Sequence, Start and End fields', () => {
  it('a rubber-band draft shows the exact range in the three fields, with focus on the comment', async () => {
    const { user } = setup()
    await user.click(await screen.findByRole('button', { name: 'start rubber band' }))
    await screen.findByRole('textbox', { name: 'Comment' })
    expect(sequenceBox().value).toBe('NC_000001.1')
    expect(startBox().value).toBe('1,201')
    expect(endBox().value).toBe('1,400')
    expect(screen.getByRole('heading', { name: 'Comment on NC_000001.1:1,201..1,400' })).toBeTruthy()
    await waitFor(() => {
      expect(document.activeElement).toBe(bodyBox())
    })
  })

  it('the select lists chromosomes with their first alias, then other sequences in a group', async () => {
    const { user } = setup()
    await user.click(await screen.findByRole('button', { name: /^New comment/ }))
    const select = await screen.findByRole<HTMLSelectElement>('combobox', { name: 'Sequence' })
    const labels = (parent: ParentNode) => [...parent.querySelectorAll('option')].map((o) => o.textContent)
    const group = select.querySelector('optgroup')
    expect(group?.label).toBe('Other sequences')
    expect(labels(group as ParentNode)).toEqual(['NW_000001.1 (scaf1)', 'NW_000002.1'])
    // Chromosomes come first, directly under the select; the placeholder leads.
    const direct = [...select.children].filter((c) => c.tagName === 'OPTION').map((c) => c.textContent)
    expect(direct).toEqual(['Choose a sequence', 'NC_000001.1 (1)', 'NC_000002.1 (2)'])
    expect(select.lastElementChild).toBe(group)
  })

  it('a feature draft has no Sequence, Start or End field', async () => {
    const { user } = setup()
    await user.click(await screen.findByRole('button', { name: 'start feature' }))
    await screen.findByRole('textbox', { name: 'Comment' })
    expect(screen.queryByRole('combobox', { name: 'Sequence' })).toBeNull()
    expect(screen.queryByRole('textbox', { name: 'Start' })).toBeNull()
    expect(screen.queryByRole('textbox', { name: 'End' })).toBeNull()
    expect(screen.getByRole('heading', { name: 'Comment on NC_000001.1:601..800' })).toBeTruthy()
  })

  it('the heading follows what is typed and falls back to "New comment" when it is not valid', async () => {
    await openEmptyForm()
    fill('NC_000001.1', '1,201', '1,400')
    expect(screen.getByRole('heading', { name: 'Comment on NC_000001.1:1,201..1,400' })).toBeTruthy()
    fill('NC_000002.1', '5', '5')
    expect(screen.getByRole('heading', { name: 'Comment on NC_000002.1:5..5' })).toBeTruthy()
    typeEnd('')
    expect(screen.getByRole('heading', { name: 'New comment' })).toBeTruthy()
    fill('NC_000001.1', '1', '9999')
    expect(screen.getByRole('heading', { name: 'New comment' })).toBeTruthy()
  })

  it('editing any prefilled field changes the heading', async () => {
    const { user } = setup()
    await user.click(await screen.findByRole('button', { name: 'start rubber band' }))
    await screen.findByRole('combobox', { name: 'Sequence' })
    chooseSequence('NC_000002.1')
    expect(screen.getByRole('heading', { name: 'Comment on NC_000002.1:1,201..1,400' })).toBeTruthy()
    typeStart('10')
    typeEnd('20')
    expect(screen.getByRole('heading', { name: 'Comment on NC_000002.1:10..20' })).toBeTruthy()
  })

  it('does not take focus back while typing', async () => {
    const { user } = await openEmptyForm()
    await user.click(bodyBox())
    fill('NC_000001.1', '1', '2')
    expect(document.activeElement).toBe(bodyBox())
  })

  it('Start and End are one base wide when they are equal', async () => {
    await openEmptyForm()
    fill('NC_000001.1', '7', '7')
    expect(screen.getByRole('heading', { name: 'Comment on NC_000001.1:7..7' })).toBeTruthy()
  })
})

describe('a bad value', () => {
  const field = { sequence: sequenceBox, start: startBox, end: endBox }

  it.each([
    ['an empty start', 'NC_000001.1', '', '10', 'start', WHOLE],
    ['an empty end', 'NC_000001.1', '1', '', 'end', WHOLE],
    ['letters in the start', 'NC_000001.1', 'abc', '10', 'start', WHOLE],
    ['an exponent in the end', 'NC_000001.1', '1', '1e3', 'end', WHOLE],
    ['a decimal start', 'NC_000001.1', '1.5', '10', 'start', WHOLE],
    ['a negative end', 'NC_000001.1', '1', '-1', 'end', WHOLE],
    ['a start of 0', 'NC_000001.1', '0', '10', 'start', 'Positions start at 1.'],
    ['an end of 0', 'NC_000001.1', '1', '0', 'end', 'Positions start at 1.'],
    ['a start after the end', 'NC_000001.1', '20', '10', 'start', 'The start must not be after the end.'],
    ['an end past the length', 'NC_000001.1', '1', '5,001', 'end', 'NC_000001.1 is 5,000 bp long.'],
    ['an end past the other length', 'NC_000002.1', '1', '10001', 'end', 'NC_000002.1 is 10,000 bp long.'],
  ] as const)('%s: the message is on the %s field', async (_name, sequence, start, end, name, message) => {
    const { user, createThread } = await openEmptyForm()
    fill(sequence, start, end)
    typeBody('a fine comment')
    await user.click(post())
    expect(screen.getByText(message)).toBeTruthy()
    const box = field[name]()
    expect(box.getAttribute('aria-invalid')).toBe('true')
    const describedBy = box.getAttribute('aria-describedby') ?? ''
    expect(describedBy).not.toBe('')
    expect(document.getElementById(describedBy)?.textContent).toBe(message)
    expect(document.activeElement).toBe(box)
    for (const [other, get] of Object.entries(field)) {
      if (other !== name) expect(get().getAttribute('aria-invalid')).toBeNull()
    }
    expect(bodyBox().getAttribute('aria-invalid')).toBeNull()
    expect(createThread).not.toHaveBeenCalled()
  })

  it('no sequence chosen asks for one, on the select', async () => {
    const { user, createThread } = await openEmptyForm()
    typeStart('1')
    typeEnd('10')
    typeBody('hello')
    await user.click(post())
    expect(screen.getByText(CHOOSE)).toBeTruthy()
    expect(sequenceBox().getAttribute('aria-invalid')).toBe('true')
    expect(document.getElementById(sequenceBox().getAttribute('aria-describedby') ?? '')?.textContent).toBe(CHOOSE)
    expect(document.activeElement).toBe(sequenceBox())
    expect(startBox().getAttribute('aria-invalid')).toBeNull()
    expect(createThread).not.toHaveBeenCalled()
  })

  it('an unknown sequence in a restored draft names what was kept, as text not markup', async () => {
    keep({
      accession: ACC,
      target: { kind: 'range' },
      id: uuid(60),
      body: 'hello',
      sequence: '<img src=x onerror=alert(1)>',
      start: '1',
      end: '2',
    })
    const { user, createThread } = setup()
    await waitFor(() => {
      expect(bodyBox().value).toBe('hello')
    })
    await user.click(post())
    expect(screen.getByText('There is no sequence named <img src=x onerror=alert(1)> in this assembly.')).toBeTruthy()
    expect(document.querySelector('aside img')).toBeNull()
    expect(document.activeElement).toBe(sequenceBox())
    expect(createThread).not.toHaveBeenCalled()
  })

  it('several bad fields each show their own message; focus goes to the first of them', async () => {
    const { user, createThread } = await openEmptyForm()
    typeStart('x')
    typeEnd('0')
    typeBody('hello')
    await user.click(post())
    expect(screen.getByText(CHOOSE)).toBeTruthy()
    expect(screen.getByText(WHOLE)).toBeTruthy()
    expect(screen.getByText('Positions start at 1.')).toBeTruthy()
    expect(document.activeElement).toBe(sequenceBox())
    for (const box of [sequenceBox(), startBox(), endBox()]) expect(box.getAttribute('aria-invalid')).toBe('true')
    expect(createThread).not.toHaveBeenCalled()
  })

  it('with the sequence fine, focus goes to Start before End', async () => {
    const { user } = await openEmptyForm()
    fill('NC_000001.1', '', '')
    await user.click(post())
    expect(screen.getAllByText(WHOLE)).toHaveLength(2)
    expect(document.activeElement).toBe(startBox())
  })

  it('with only End bad, focus goes to End', async () => {
    const { user } = await openEmptyForm()
    fill('NC_000001.1', '1', 'x')
    await user.click(post())
    expect(document.activeElement).toBe(endBox())
  })

  it('a new draft replacing the form starts clean: the old messages do not carry over', async () => {
    const { user, createThread } = await openEmptyForm()
    typeStart('1')
    typeEnd('10')
    await user.click(post())
    expect(screen.getByText(CHOOSE)).toBeTruthy()
    // The body is empty, so a rubber band may replace this draft.
    await user.click(screen.getByRole('button', { name: 'start rubber band' }))
    await waitFor(() => {
      expect(screen.queryByText(CHOOSE)).toBeNull()
    })
    expect(sequenceBox().getAttribute('aria-invalid')).toBeNull()
    expect(createThread).not.toHaveBeenCalled()
  })

  it('the fields are checked before the body: the bad field takes focus and nothing is sent', async () => {
    const { user, createThread } = await openEmptyForm()
    fill('NC_000001.1', 'x', '5')
    await user.click(post())
    expect(screen.getByText(WHOLE)).toBeTruthy()
    // The body message may show alongside; the field is what takes focus.
    expect(document.activeElement).toBe(startBox())
    expect(createThread).not.toHaveBeenCalled()
  })

  it('good fields with an empty body show the body message and focus the comment', async () => {
    const { user, createThread } = await openEmptyForm()
    fill('NC_000001.1', '5', '9')
    await user.click(post())
    expect(screen.getByText('Write a comment.')).toBeTruthy()
    expect(sequenceBox().getAttribute('aria-invalid')).toBeNull()
    expect(startBox().getAttribute('aria-invalid')).toBeNull()
    expect(endBox().getAttribute('aria-invalid')).toBeNull()
    expect(document.activeElement).toBe(bodyBox())
    expect(createThread).not.toHaveBeenCalled()
  })

  it('typing in Start or End clears both their messages (they are checked together) and leaves the Sequence one', async () => {
    const { user } = await openEmptyForm()
    typeStart('x')
    typeEnd('y')
    typeBody('hello')
    await user.click(post())
    expect(screen.getAllByText(WHOLE)).toHaveLength(2)
    expect(screen.getByText(CHOOSE)).toBeTruthy()
    await user.type(startBox(), '1')
    expect(screen.queryByText(WHOLE)).toBeNull()
    for (const box of [startBox(), endBox()]) {
      expect(box.getAttribute('aria-invalid')).toBeNull()
      expect(box.getAttribute('aria-describedby')).toBeNull()
    }
    expect(screen.getByText(CHOOSE)).toBeTruthy()
    expect(sequenceBox().getAttribute('aria-invalid')).toBe('true')
  })

  it('fixing End clears "start after end" on Start', async () => {
    const { user } = await openEmptyForm()
    fill('NC_000001.1', '50', '10')
    typeBody('hello')
    await user.click(post())
    expect(screen.getByText('The start must not be after the end.')).toBeTruthy()
    expect(startBox().getAttribute('aria-invalid')).toBe('true')
    await user.type(endBox(), '0')
    expect(screen.queryByText('The start must not be after the end.')).toBeNull()
    expect(startBox().getAttribute('aria-invalid')).toBeNull()
  })

  it('choosing a sequence clears its message', async () => {
    const { user } = await openEmptyForm()
    typeStart('1')
    typeEnd('2')
    typeBody('hello')
    await user.click(post())
    expect(screen.getByText(CHOOSE)).toBeTruthy()
    await user.selectOptions(sequenceBox(), 'NC_000001.1')
    expect(screen.queryByText(CHOOSE)).toBeNull()
    expect(sequenceBox().getAttribute('aria-invalid')).toBeNull()
  })

  it('fixing it and posting again works, with the first id', async () => {
    const { user, createThread, onOpenThread } = await openEmptyForm()
    createThread.mockResolvedValue(thread('t-1'))
    fill('NC_000001.1', '1', '99999')
    typeBody('hello')
    await user.click(post())
    expect(createThread).not.toHaveBeenCalled()
    typeEnd('99')
    await user.click(post())
    await waitFor(() => {
      expect(onOpenThread).toHaveBeenCalledWith('t-1')
    })
    // A client-side rejection is not a failed attempt: nothing was sent, so the id is not retired.
    expect(createThread.mock.calls[0]?.[0]).toBe(uuid(1))
  })
})

describe('posting typed fields', () => {
  it('sends the resolved region: canonical name, 0-based half-open, body as typed', async () => {
    const { user, createThread, onOpenThread } = await openEmptyForm()
    createThread.mockResolvedValue(thread('made'))
    fill('NC_000001.1', ' 1,201 ', '1,400 ')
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

  it('Start equal to End is a one-base thread', async () => {
    const { user, createThread } = await openEmptyForm()
    createThread.mockResolvedValue(thread('t'))
    fill('NC_000002.1', '5,000', '5,000')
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
    fill('NC_000001.1', '4,990', '5,000')
    typeBody('end')
    await user.click(post())
    await waitFor(() => {
      expect(createThread).toHaveBeenCalled()
    })
    expect(createThread.mock.calls[0]?.[1]).toMatchObject({ start: 4989, end: 5000 })
  })

  it('a rubber-band draft posts its exact region when the fields are left alone', async () => {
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

  it('a rubber-band draft posts the edited fields, not the original region', async () => {
    const { user, createThread } = setup()
    createThread.mockResolvedValue(thread('t'))
    await user.click(await screen.findByRole('button', { name: 'start rubber band' }))
    await screen.findByRole('combobox', { name: 'Sequence' })
    fill('NC_000002.1', '100', '200')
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
    fill('NC_000001.1', '1', '9')
    typeBody('x')
    await user.click(post())
    await waitFor(() => {
      expect(screen.queryByRole('combobox', { name: 'Sequence' })).toBeNull()
    })
    expect(newCommentButton()).toBeTruthy()
  })

  it('Cancel makes no request and forgets the typed fields', async () => {
    const { user, createThread } = await openEmptyForm()
    fill('NC_000001.1', '1', '9')
    typeBody('x')
    await user.click(screen.getByRole('button', { name: 'Cancel' }))
    expect(createThread).not.toHaveBeenCalled()
    await user.click(screen.getByRole('button', { name: /^New comment/ }))
    expect(sequenceBox().value).toBe('')
    expect(startBox().value).toBe('')
    expect(endBox().value).toBe('')
  })
})

describe('the request id', () => {
  async function fillAndFailOnce(error: ApiFailure) {
    const ctx = await openEmptyForm()
    ctx.createThread.mockRejectedValue(error)
    fill('NC_000001.1', '1', '9')
    typeBody('same text')
    await ctx.user.click(post())
    await screen.findByRole('alert')
    await waitFor(() => {
      expect(post().disabled).toBe(false)
    })
    return ctx
  }

  it('the same fields and body are re-sent with the same id', async () => {
    const { user, createThread } = await fillAndFailOnce(new ApiFailure(0, 'down'))
    await user.click(post())
    await waitFor(() => {
      expect(createThread).toHaveBeenCalledTimes(2)
    })
    expect(createThread.mock.calls[1]?.[0]).toBe(createThread.mock.calls[0]?.[0])
    expect(createThread.mock.calls[1]?.[1]).toEqual(createThread.mock.calls[0]?.[1])
  })

  it.each([
    [
      'End',
      () => {
        typeEnd('10')
      },
      { start: 0, end: 10 },
    ],
    [
      'Start',
      () => {
        typeStart('2')
      },
      { start: 1, end: 9 },
    ],
    [
      'Sequence',
      () => {
        chooseSequence('NC_000002.1')
      },
      { sequence: 'NC_000002.1', start: 0, end: 9 },
    ],
  ] as const)('a changed %s after a failure gets a new id and the new region', async (_name, edit, expected) => {
    const { user, createThread } = await fillAndFailOnce(new ApiFailure(503, 'later'))
    edit()
    await user.click(post())
    await waitFor(() => {
      expect(createThread).toHaveBeenCalledTimes(2)
    })
    expect(createThread.mock.calls[1]?.[0]).not.toBe(createThread.mock.calls[0]?.[0])
    expect(createThread.mock.calls[0]?.[1]).toMatchObject({ sequence: 'NC_000001.1', start: 0, end: 9 })
    expect(createThread.mock.calls[1]?.[1]).toMatchObject(expected)
  })

  it('after the new id is used, a further failure and the same content re-send that id again', async () => {
    const { user, createThread } = await fillAndFailOnce(new ApiFailure(0, 'down'))
    typeEnd('10')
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

  it('a field change before any failure keeps the id', async () => {
    const { user, createThread } = await openEmptyForm()
    createThread.mockResolvedValue(thread('t'))
    fill('NC_000001.1', '1', '9')
    typeEnd('12')
    chooseSequence('NC_000002.1')
    typeBody('x')
    await user.click(post())
    await waitFor(() => {
      expect(createThread).toHaveBeenCalled()
    })
    expect(createThread.mock.calls[0]?.[0]).toBe(uuid(1))
  })
})

describe('a draft kept across a sign-in', () => {
  it('keeps the typed fields after a 401 and restores them', async () => {
    const { user, createThread } = await openEmptyForm()
    createThread.mockRejectedValue(new ApiFailure(401, 'no session'))
    fill('NC_000001.1', '10', '20')
    typeBody('typed while the session ended')
    await user.click(post())
    await waitFor(() => {
      expect(take(ACC)).toMatchObject({
        sequence: 'NC_000001.1',
        start: '10',
        end: '20',
        body: 'typed while the session ended',
      })
    })
  })

  it('a stored draft with typed text and no region comes back as it was', async () => {
    keep({
      accession: ACC,
      target: { kind: 'range' },
      id: uuid(50),
      body: 'half',
      sequence: 'NC_000001.1',
      start: '5',
      end: '',
    })
    setup()
    await waitFor(() => {
      expect(bodyBox().value).toBe('half')
    })
    expect(sequenceBox().value).toBe('NC_000001.1')
    expect(startBox().value).toBe('5')
    expect(endBox().value).toBe('')
    expect(screen.getByRole('heading', { name: 'New comment' })).toBeTruthy()
  })

  it('a draft kept with the old single location comes back split into the three fields', async () => {
    sessionStorage.setItem(
      'gb.comment-draft',
      JSON.stringify({
        accession: ACC,
        target: { kind: 'range' },
        id: uuid(52),
        body: 'old',
        location: 'chr1:1,201..1,400',
        savedAt: Date.now(),
      }),
    )
    setup()
    await waitFor(() => {
      expect(bodyBox().value).toBe('old')
    })
    // The alias stands for its sequence: the select shows the canonical one.
    expect(sequenceBox().value).toBe('NC_000001.1')
    expect(startBox().value).toBe('1,201')
    expect(endBox().value).toBe('1,400')
    expect(screen.getByRole('heading', { name: 'Comment on NC_000001.1:1,201..1,400' })).toBeTruthy()
  })

  it('a restored draft with complete fields can post them, an alias resolving to its sequence', async () => {
    keep({
      accession: ACC,
      target: { kind: 'range' },
      id: uuid(51),
      body: 'ok',
      sequence: '2',
      start: '1',
      end: '5',
    })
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
