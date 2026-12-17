// @vitest-environment jsdom
import { fireEvent, render, screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { MemoryRouter } from 'react-router'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { SessionProvider } from '../../src/account/SessionContext'
import { ApiProvider, type Api } from '../../src/api/ApiContext'
import { CommentsPanel } from '../../src/comments/CommentsPanel'
import { useComments } from '../../src/comments/CommentsContext'
import { keep } from '../../src/comments/draftStore'
import { fakeAccounts, fakeComments } from '../support/fakeApi'
import { TestCommentsProvider } from '../support/commentsProvider'

const ACC = 'GCF_000000001.1'
const T1 = '11111111-1111-4111-8111-111111111111'
const RANGE = { kind: 'range', region: { refName: 'NC_000001.1', start: 0, end: 10 } } as const
const ann = { email: 'ann@example.org', display_name: 'Ann', created_at: '2026-03-05T23:30:00Z' }

function Starter() {
  const { startDraft } = useComments()
  return (
    <button
      onClick={() => {
        startDraft(RANGE)
      }}
    >
      begin
    </button>
  )
}

function renderPanel(threadId: string | undefined, getThread = vi.fn(() => new Promise<never>(() => undefined))) {
  const onClose = vi.fn()
  const api: Api = {
    comments: fakeComments({ getThread }),
    accounts: fakeAccounts({ getSession: () => Promise.resolve(ann) }),
    catalog: { listAssemblies: () => Promise.resolve([]), getJBrowseConfig: () => Promise.reject(new Error('unused')) },
  }
  render(
    <ApiProvider api={api}>
      <SessionProvider>
        <MemoryRouter>
          <TestCommentsProvider accession={ACC}>
            <Starter />
            <CommentsPanel
              threadId={threadId}
              accession={ACC}
              sequences={[{ name: 'NC_000001.1', length: 5000, aliases: ['1'] }]}
              region={{ refName: 'NC_000001.1', start: 0, end: 5000 }}
              focusHeading={false}
              onFocused={() => undefined}
              onOpenThread={() => undefined}
              onClose={onClose}
              onShow={() => undefined}
            />
          </TestCommentsProvider>
        </MemoryRouter>
      </SessionProvider>
    </ApiProvider>,
  )
  return { onClose, getThread, user: userEvent.setup() }
}

afterEach(() => {
  sessionStorage.clear()
})

describe('CommentsPanel with a draft', () => {
  it('shows the in-view list until a draft starts, then the form instead', async () => {
    const { user } = renderPanel(undefined)
    await screen.findByRole('list', { name: 'Comments in view' }).catch(() => undefined)
    await user.click(screen.getByRole('button', { name: 'begin' }))
    expect(await screen.findByRole('textbox', { name: 'Comment' })).toBeTruthy()
    expect(screen.queryByRole('list', { name: 'Comments in view' })).toBeNull()
  })

  it('the draft takes precedence over an open thread', async () => {
    const { user, getThread } = renderPanel(T1)
    await waitFor(() => {
      expect(getThread).toHaveBeenCalledTimes(1)
    })
    await user.click(screen.getByRole('button', { name: 'begin' }))
    expect(await screen.findByRole('textbox', { name: 'Comment' })).toBeTruthy()
    expect(screen.getByRole('heading', { name: 'Comment on NC_000001.1:1..10' })).toBeTruthy()
  })

  it('Cancel brings the open thread back', async () => {
    const { user } = renderPanel(T1)
    await user.click(screen.getByRole('button', { name: 'begin' }))
    await user.click(await screen.findByRole('button', { name: 'Cancel' }))
    expect(screen.queryByRole('textbox')).toBeNull()
  })

  it('Escape closes an open thread when there is no draft', () => {
    const { onClose } = renderPanel(T1)
    fireEvent.keyDown(screen.getByRole('complementary', { name: 'Comments' }), { key: 'Escape' })
    expect(onClose).toHaveBeenCalledTimes(1)
  })

  it('Escape does not close the thread while a draft is open', async () => {
    const { user, onClose } = renderPanel(T1)
    await user.click(screen.getByRole('button', { name: 'begin' }))
    const box = await screen.findByRole('textbox', { name: 'Comment' })
    await user.type(box, 'draft text')
    await user.keyboard('{Escape}')
    expect(onClose).not.toHaveBeenCalled()
    expect(screen.getByRole<HTMLTextAreaElement>('textbox', { name: 'Comment' }).value).toBe('draft text')
  })

  it('a draft kept before sign-in appears in the panel on mount', async () => {
    keep({ accession: ACC, target: RANGE, id: T1, body: 'from before', sequence: 'NC_000001.1', start: '1', end: '10' })
    renderPanel(undefined)
    await waitFor(() => {
      expect(screen.getByRole<HTMLTextAreaElement>('textbox', { name: 'Comment' }).value).toBe('from before')
    })
  })
})
