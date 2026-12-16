import type { ApiClient } from './client'
import { send, sendNoContent } from './send'
import type { components } from './schema'

export type Markers = components['schemas']['Markers']
export type ThreadSummary = components['schemas']['ThreadSummary']
export type ThreadPage = components['schemas']['ThreadPage']
export type MarkerBin = components['schemas']['MarkerBin']
export type Thread = components['schemas']['Thread']
export type Comment = components['schemas']['Comment']
export type CommentRevision = components['schemas']['CommentRevision']
export type FeaturePart = components['schemas']['FeaturePart']

export interface NewThreadInput {
  assembly: string
  sequence: string
  /** 0-based. */
  start: number
  /** Exclusive. */
  end: number
  body: string
  featureContext?: { annotationSetId: string; featureId: string; part: FeaturePart }
}

export interface CommentsApi {
  /** No signal from JBrowse's adapter (it cannot cancel); the in-view list passes one. */
  getMarkers(assembly: string, sequence: string, start: number, end: number, signal?: AbortSignal): Promise<Markers>
  getThread(id: string, signal: AbortSignal): Promise<Thread>
  /** One page (50) of the genome's threads, newest activity first; pass the previous `next_cursor` for the next. */
  listThreads(accession: string, page: { cursor?: string }, signal: AbortSignal): Promise<ThreadPage>
  /** 201 and 200 (a replay) both resolve. */
  createThread(id: string, input: NewThreadInput): Promise<Thread>
  /** 201 and 200 (a replay) both resolve. */
  reply(threadId: string, commentId: string, body: string): Promise<Comment>
  deleteComment(commentId: string): Promise<void>
  /** 200 also when the body is unchanged (no write). 409 when `expectedRevision` is not current. */
  editComment(commentId: string, body: string, expectedRevision: number): Promise<Comment>
  /** Every version, oldest first; the last is the current text. */
  listCommentRevisions(commentId: string, signal: AbortSignal): Promise<CommentRevision[]>
}

export function httpCommentsApi(client: ApiClient): CommentsApi {
  return {
    getMarkers(assembly, sequence, start, end, signal) {
      return send(signal, () =>
        client.GET('/assemblies/{asm}/markers', {
          params: { path: { asm: assembly }, query: { seq: sequence, start, end } },
          signal,
        }),
      )
    },
    getThread(id, signal) {
      return send(signal, () => client.GET('/threads/{id}', { params: { path: { id } }, signal }))
    },
    listThreads(accession, { cursor }, signal) {
      return send(signal, () =>
        client.GET('/assemblies/{asm}/threads', {
          params: { path: { asm: accession }, query: cursor === undefined ? {} : { cursor } },
          signal,
        }),
      )
    },
    createThread(id, input) {
      const { featureContext } = input
      return send(undefined, () =>
        client.PUT('/threads/{id}', {
          params: { path: { id } },
          body: {
            assembly: input.assembly,
            sequence: input.sequence,
            start: input.start,
            end: input.end,
            body: input.body,
            ...(featureContext && {
              feature_context: {
                annotation_set_id: featureContext.annotationSetId,
                feature_id: featureContext.featureId,
                part: featureContext.part,
              },
            }),
          },
        }),
      )
    },
    reply(threadId, commentId, body) {
      return send(undefined, () =>
        client.PUT('/threads/{id}/comments/{cid}', {
          params: { path: { id: threadId, cid: commentId } },
          body: { body },
        }),
      )
    },
    deleteComment(commentId) {
      return sendNoContent(() => client.DELETE('/comments/{cid}', { params: { path: { cid: commentId } } }))
    },
    editComment(commentId, body, expectedRevision) {
      return send(undefined, () =>
        client.PATCH('/comments/{cid}', {
          params: { path: { cid: commentId } },
          body: { body, expected_revision: expectedRevision },
        }),
      )
    },
    async listCommentRevisions(commentId, signal) {
      const result = await send(signal, () =>
        client.GET('/comments/{cid}/revisions', { params: { path: { cid: commentId } }, signal }),
      )
      return result.revisions
    },
  }
}
