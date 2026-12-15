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
 * Writes are limited to 20 new comments an hour per user (CommentPolicy.NewCommentLimit). A whole run, all three
 * browsers included, shares one stack, so a spec creates its threads once in `beforeAll` and says which user it uses:
 * markers.spec uses alice (1 comment per browser), comments-panel.spec uses bob (3 per browser), permalink.spec uses
 * alice (1 per browser), marker-preview.spec uses alice (1 per browser), comments-create.spec uses alice (up to 2 per
 * browser: the rubber-band test and the in-view list test). Alice is at 5 per browser, 15 of 20 for a three-browser run.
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
