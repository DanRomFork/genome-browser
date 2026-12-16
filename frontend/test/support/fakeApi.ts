import type { AccountsApi } from '../../src/api/accounts'
import type { CommentsApi } from '../../src/api/comments'

/** Accounts stub for tests that do not exercise sign-in: anonymous, every write rejects. */
export function fakeAccounts(overrides: Partial<AccountsApi> = {}): AccountsApi {
  const unused = () => Promise.reject(new Error('unused'))
  return {
    getSession: () => Promise.resolve(undefined),
    signUp: unused,
    logIn: unused,
    logOut: unused,
    changePassword: unused,
    resetPassword: unused,
    deleteMe: unused,
    ...overrides,
  }
}

/** Comments stub for tests that do not exercise comments: no markers and no listed threads, every other call rejects. */
export function fakeComments(overrides: Partial<CommentsApi> = {}): CommentsApi {
  const unused = () => Promise.reject(new Error('unused'))
  return {
    getMarkers: () => Promise.resolve({ threads: [], bins: [] }),
    getThread: unused,
    listThreads: () => Promise.resolve({ threads: [] }),
    createThread: unused,
    reply: unused,
    deleteComment: unused,
    editComment: unused,
    listCommentRevisions: () => Promise.resolve([]),
    ...overrides,
  }
}
