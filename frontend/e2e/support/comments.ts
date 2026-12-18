import { request, type APIRequestContext } from '@playwright/test'
import { randomUUID } from 'node:crypto'
import { readFileSync } from 'node:fs'
import { baseURL } from './base-url.ts'
import { createInvite } from './invites.ts'
import { usersFile } from './stack.ts'

export interface CreatedThread {
  threadId: string
  commentId: string
}

/**
 * Creates a thread through the public API with the request context's cookies (use the `signedIn` fixture first).
 * Writes need an allowed Origin header, which a page would send itself.
 */
export async function createThread(
  request: APIRequestContext,
  where: { assembly: string; sequence: string; start: number; end: number },
  body: string,
): Promise<CreatedThread> {
  const threadId = randomUUID()
  const response = await request.put(`/api/v1/threads/${threadId}`, {
    data: { ...where, body },
    headers: { Origin: new URL(baseURL).origin },
  })
  if (response.status() !== 201) throw new Error(`createThread: ${String(response.status())} ${await response.text()}`)
  const thread = (await response.json()) as { comments: { id: string }[] }
  const first = thread.comments.at(0)
  if (!first) throw new Error('createThread: no first comment')
  return { threadId, commentId: first.id }
}

/**
 * A failed-request entry of `pageProblems` for a markers request the page aborted on purpose (a refresh cancels the one
 * in flight with an AbortController). The error text differs per browser: Chromium net::ERR_ABORTED, Firefox
 * NS_BINDING_ABORTED, WebKit "Load request cancelled".
 */
export const isMarkersAbort = (problem: string): boolean =>
  problem.startsWith('request failed:') &&
  problem.includes('/markers?') &&
  /\((net::ERR_ABORTED|NS_BINDING_ABORTED|Load request cancelled|cancelled)\)$/.test(problem)

/**
 * Noise from loads cancelled when the page navigates away: failed-request wordings per browser, and a console error
 * that Firefox logs from JBrowse's chunks (assets/Palette-*.js, util-*.js, serverSideRenderedBlock-*.js) whose text is only
 * "Error" (or an object handle).
 * Our code does not log the Firefox one (src logs console.error only in ErrorBoundary, for render errors). WebKit
 * rejects a lazy route chunk that a full page.goto cancels ("Importing a module script failed."); our ErrorBoundary
 * then logs that, with the component stack, on the page being left. WebKit also reports a fetch that the
 * navigation cancels (assemblies, jbrowse-config, genome files under /data/) as a page error ending "due to access control checks.". The console forms are matched by text and source
 * together, never by the bare word "Error".
 */
export const isAbortNoise = (problem: string): boolean =>
  /ERR_ABORTED|NS_BINDING_ABORTED|cancelled/i.test(problem) ||
  /^pageerror: .*\/(api\/v1|data)\/[^ ]* due to access control checks\.$/.test(problem) ||
  /^console: TypeError: Importing a module script failed\./.test(problem) ||
  /^console: (Error|JSHandle@object)( \[[^\]]*\/assets\/(Palette|util|serverSideRenderedBlock)-[^\]/]*\.js:\d+\])?$/.test(
    problem,
  )

/** Deletes a comment (its thread disappears from the markers when no visible comment is left). */
export async function deleteComment(request: APIRequestContext, commentId: string): Promise<void> {
  const response = await request.delete(`/api/v1/comments/${commentId}`, {
    headers: { Origin: new URL(baseURL).origin },
  })
  if (response.status() !== 204) throw new Error(`deleteComment: ${String(response.status())}`)
}

/** Edits a comment through the public API (not rate limited; `expectedRevision` is the revision being replaced). */
export async function editComment(
  request: APIRequestContext,
  commentId: string,
  body: string,
  expectedRevision: number,
): Promise<void> {
  const response = await request.patch(`/api/v1/comments/${commentId}`, {
    data: { body, expected_revision: expectedRevision },
    headers: { Origin: new URL(baseURL).origin },
  })
  if (response.status() !== 200) throw new Error(`editComment: ${String(response.status())} ${await response.text()}`)
}

/** Replies in a thread through the public API; returns the new comment's id. */
export async function reply(request: APIRequestContext, threadId: string, body: string): Promise<string> {
  const commentId = randomUUID()
  const response = await request.put(`/api/v1/threads/${threadId}/comments/${commentId}`, {
    data: { body },
    headers: { Origin: new URL(baseURL).origin },
  })
  if (response.status() !== 201) throw new Error(`reply: ${String(response.status())} ${await response.text()}`)
  return commentId
}

/**
 * An API client signed in as a seeded user, for `beforeAll` and `afterAll` (the test-scoped `signedIn` fixture is not
 * available there). Dispose it when done.
 *
 * Writes are limited to 20 new comments an hour per user (CommentPolicy.NewCommentLimit), replies included. The count
 * is per stack. `scripts/check-all.sh e2e` and CI run one project at a time (`playwright test --project=$p`), each with
 * its own global setup and a fresh stack, so one project's budget is what matters there. A single `npx playwright test`
 * across all three projects shares one stack, and the counts add up.
 *
 * Per project, alice makes 7 comments: markers.spec 1, permalink.spec 1, marker-preview.spec 1, comments-panel.spec 1
 * (the own-comment test), comments-create.spec 3 (rubber band, in-view list, plus-strand exon). Bob makes 6:
 * comments-panel.spec 3 (a thread, a reply and a second thread), comments-create.spec 3 (minus-strand exon, intron,
 * gene). Headroom for one project: alice 13, bob 14. For three projects on one stack: alice 21 (one over the limit,
 * so a shared three-project run of everything fails at alice's last write), bob 18 (2 left).
 *
 * New writing specs should not draw on alice or bob: use a fresh invited user (`throwawayUser()` below), whose budget
 * is its own. The coordinate-entry specs in comments-create.spec.ts do (one throwaway user per project run, so they
 * add nothing to the counts above). So does comments-reply.spec.ts (two throwaway users, one write each per project).
 * So does comments-read.spec.ts (two throwaway users: 3 writes and 1 write per project; the second then deletes its account).
 * So does comments-edit.spec.ts (one throwaway user: 3 thread creates per project; edits are not counted or limited).
 * So does assembly-switcher.spec.ts (one throwaway user, one thread create per project).
 */
export async function apiAs(name: 'alice' | 'bob'): Promise<APIRequestContext> {
  const file = JSON.parse(readFileSync(usersFile, 'utf8')) as { users: { email: string; session: string }[] }
  const user = file.users.find((u) => u.email.startsWith(`${name}@`))
  if (!user) throw new Error(`no seeded user ${name}`)
  return request.newContext({
    baseURL,
    ignoreHTTPSErrors: true,
    extraHTTPHeaders: { Cookie: `gb_session=${user.session}` },
  })
}

export interface ThrowawayUser {
  email: string
  display_name: string
  password: string
  /** The `gb_session` cookie value; the same shape as a seeded user, so `signedIn(user)` signs the page in by cookie. */
  session: string
  /** An API client signed in as this user (Cookie and Origin set). Dispose it when done. */
  api: APIRequestContext
}

const SESSION_COOKIE = /(?:^|\s)gb_session=([^;]+)/

/**
 * A new account for one spec: an invite from the CLI (as invites.ts does, several seconds, so set a long test timeout),
 * then POST /signup, which returns the session cookie in Set-Cookie. It never touches /login, which nginx rate limits.
 */
export async function throwawayUser(label = 'throwaway'): Promise<ThrowawayUser> {
  const origin = new URL(baseURL).origin
  const unique = `${String(Date.now())}${Math.random().toString(36).slice(2, 8)}`
  const email = `${label}-${unique}@e2e.test`
  const display_name = 'Throwaway User'
  const password = 'a long e2e passphrase'
  const token = createInvite(email)
  const signup = await request.newContext({ baseURL, ignoreHTTPSErrors: true })
  let session: string | undefined
  try {
    const response = await signup.post('/api/v1/signup', {
      data: { invite_token: token, email, display_name, password, accept_terms: true },
      headers: { Origin: origin },
    })
    if (response.status() !== 201) throw new Error(`signup: ${String(response.status())} ${await response.text()}`)
    session = response
      .headersArray()
      .filter((h) => h.name.toLowerCase() === 'set-cookie')
      .map((h) => SESSION_COOKIE.exec(h.value)?.[1])
      .find((v) => v !== undefined)
  } finally {
    await signup.dispose()
  }
  if (!session) throw new Error('signup: no gb_session cookie in Set-Cookie')
  const api = await request.newContext({
    baseURL,
    ignoreHTTPSErrors: true,
    extraHTTPHeaders: { Cookie: `gb_session=${session}`, Origin: origin },
  })
  return { email, display_name, password, session, api }
}
