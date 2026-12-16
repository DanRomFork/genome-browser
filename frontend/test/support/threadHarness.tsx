/* eslint-disable react-refresh/only-export-components -- a test helper file: components and fixtures */
import { render } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { StrictMode } from 'react'
import { Link, MemoryRouter, Route, Routes, useLocation } from 'react-router'
import { vi } from 'vitest'
import { SessionProvider, useSession } from '../../src/account/SessionContext'
import type { AccountsApi, Me } from '../../src/api/accounts'
import { ApiProvider, type Api } from '../../src/api/ApiContext'
import type { Comment, CommentsApi, Thread } from '../../src/api/comments'
import { ThreadView } from '../../src/comments/ThreadView'
import { fakeAccounts, fakeComments } from './fakeApi'
import { TestCommentsProvider } from './commentsProvider'

export const T1 = '11111111-1111-4111-8111-111111111111'
export const ACC = 'GCF_000000001.1'
export const HERE = `/?assembly=${ACC}&thread=${T1}`
export const ann: Me = { email: 'ann@example.org', display_name: 'Ann', created_at: '2026-03-05T23:30:00Z' }

export function comment(n: number, over: Partial<Comment> = {}): Comment {
  return {
    id: `00000000-0000-4000-8000-${String(n).padStart(12, '0')}`,
    status: 'visible',
    body: `body ${String(n)}`,
    author: { display_name: `Author ${String(n)}`, deleted: false },
    revision: 1,
    created_at: `2026-12-0${String(n)}T10:00:00Z`,
    mine: false,
    ...over,
  }
}

export function thread(comments: Comment[]): Thread {
  return {
    id: T1,
    assembly: ACC,
    sequence: 'NC_000001.1',
    start: 1200,
    end: 1400,
    comment_count: comments.filter((c) => c.status === 'visible').length,
    created_at: '2026-12-01T10:00:00Z',
    last_activity_at: '2026-12-02T10:00:00Z',
    comments,
  }
}

function Where() {
  const l = useLocation()
  return <output data-testid="where">{l.pathname + l.search}</output>
}

function SignInPage() {
  const l = useLocation()
  const next = new URLSearchParams(l.search).get('next') ?? '/'
  const session = useSession()
  return (
    <>
      <p>sign-in page</p>
      <button
        type="button"
        onClick={() => {
          session.signedIn(ann)
        }}
      >
        sign in again
      </button>
      <output data-testid="notice">{(l.state as { notice?: string } | null)?.notice ?? ''}</output>
      <Link to={next}>back</Link>
    </>
  )
}

export interface HarnessOptions {
  getThread: CommentsApi['getThread']
  reply?: CommentsApi['reply']
  deleteComment?: CommentsApi['deleteComment']
  editComment?: CommentsApi['editComment']
  listCommentRevisions?: CommentsApi['listCommentRevisions']
  getSession?: AccountsApi['getSession']
  strict?: boolean
  focusHeading?: boolean
}

/** A ThreadView inside the session, router and comments providers, with a sign-in route to follow a 401 to. */
export function renderThread(options: HarnessOptions) {
  const getThread = vi.fn(options.getThread)
  const reply = vi.fn<CommentsApi['reply']>(options.reply ?? (() => Promise.reject(new Error('unused'))))
  const deleteComment = vi.fn<CommentsApi['deleteComment']>(
    options.deleteComment ?? (() => Promise.reject(new Error('unused'))),
  )
  const editComment = vi.fn<CommentsApi['editComment']>(
    options.editComment ?? (() => Promise.reject(new Error('unused'))),
  )
  const listCommentRevisions = vi.fn<CommentsApi['listCommentRevisions']>(
    options.listCommentRevisions ?? (() => Promise.resolve([])),
  )
  const api: Api = {
    comments: fakeComments({ getThread, reply, deleteComment, editComment, listCommentRevisions }),
    accounts: fakeAccounts({ getSession: options.getSession ?? (() => Promise.resolve(ann)) }),
    catalog: { listAssemblies: () => Promise.resolve([]), getJBrowseConfig: () => Promise.reject(new Error('unused')) },
  }
  const onClose = vi.fn()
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
                  <ThreadView
                    threadId={T1}
                    accession={ACC}
                    focusHeading={options.focusHeading ?? false}
                    onFocused={() => undefined}
                    onClose={onClose}
                    onShow={() => undefined}
                  />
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
  return {
    ...utils,
    getThread,
    reply,
    deleteComment,
    editComment,
    listCommentRevisions,
    onClose,
    user: userEvent.setup(),
  }
}

/** A promise settled from the test, to hold a request in flight. */
export function deferred<T>() {
  let resolve!: (value: T) => void
  let reject!: (reason: unknown) => void
  const promise = new Promise<T>((res, rej) => {
    resolve = res
    reject = rej
  })
  return { promise, resolve, reject }
}
