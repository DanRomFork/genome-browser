import { waitText } from '../account/messages'
import { ApiFailure } from '../api/errors'

const RETRYABLE = 'Something went wrong. Try again.'
const UNREACHABLE = 'Could not reach the server. Check your connection and try again.'

/** Errors of deleting a comment, other than 401 (the caller ends the session). */
export const REPLY_REMOVED = 'Your reply was posted and then removed by a moderator.'

export function deleteFailureMessage(error: unknown): string {
  if (error instanceof ApiFailure && (error.status === 0 || error.status >= 500)) return UNREACHABLE
  return RETRYABLE
}

/**
 * Errors of posting a thread or a reply, other than 401 (the caller keeps the draft and ends the session). A 400 shows
 * the server's message, which the caller renders as text.
 */
export function commentFailureMessage(error: unknown, action: 'thread' | 'reply' = 'thread'): string {
  if (!(error instanceof ApiFailure)) return RETRYABLE
  const { status } = error
  if (status === 0) return UNREACHABLE
  if (status === 400) return error.message
  if (status === 404) return action === 'reply' ? 'This thread does not exist.' : 'Could not post. Try again.'
  if (status === 409) return 'Could not post. Try again.'
  if (status === 410) return action === 'reply' ? 'This thread has been removed.' : 'This comment was removed.'
  if (status === 429)
    return `You have posted many comments in the last hour. Try again in ${waitText(error.retryAfter)}.`
  if (status === 503) return 'The annotation for this feature is not available right now. Try again later.'
  if (status >= 500) return UNREACHABLE
  return RETRYABLE
}

export const EDIT_CONFLICT_CHECKING = 'This comment was changed somewhere else. Checking its current version…'
export const EDIT_CONFLICT_UNAVAILABLE =
  'This comment was changed somewhere else, and its current version could not be loaded. Save again to retry, or cancel.'
export const EDIT_CONFLICT =
  'This comment was changed somewhere else. Its current version is shown above. Save again to replace it.'

/** Errors of saving an edit, other than 401 (the caller keeps the edit and ends the session). A 400 shows the server's message. */
export function editFailureMessage(error: unknown): string {
  if (!(error instanceof ApiFailure)) return RETRYABLE
  const { status } = error
  if (status === 0 || status >= 500) return UNREACHABLE
  if (status === 400) return error.message
  if (status === 409) return EDIT_CONFLICT
  if (status === 404 || status === 410) return 'This comment has been removed.'
  if (status === 403) return 'You can no longer edit this comment.'
  return RETRYABLE
}
