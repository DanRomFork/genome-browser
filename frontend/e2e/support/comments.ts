import type { APIRequestContext } from '@playwright/test'
import { randomUUID } from 'node:crypto'
import { baseURL } from './base-url.ts'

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
