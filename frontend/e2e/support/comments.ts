import { request, type APIRequestContext } from '@playwright/test'
import { randomUUID } from 'node:crypto'
import { readFileSync } from 'node:fs'
import { baseURL } from './base-url.ts'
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

/** Deletes a comment (its thread disappears from the markers when no visible comment is left). */
export async function deleteComment(request: APIRequestContext, commentId: string): Promise<void> {
  const response = await request.delete(`/api/v1/comments/${commentId}`, {
    headers: { Origin: new URL(baseURL).origin },
  })
  if (response.status() !== 204) throw new Error(`deleteComment: ${String(response.status())}`)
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
 * New writing specs should not draw on alice or bob: use a fresh invited user (design section 6, `throwawayUser()`:
 * an invite from the CLI, then POST /signup), whose budget is its own.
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
