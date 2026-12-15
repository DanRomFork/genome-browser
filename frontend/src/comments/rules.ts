import { strip } from '../account/rules'

// Client-side mirror of CommentBody.from (CommentBody.scala); the server stays the authority.
export const COMMENT_BODY_MAX = 10_000

/** The first rule the body breaks, in the server's order (length, control characters, blank), or undefined. */
export function commentBodyProblem(raw: string): string | undefined {
  if (Array.from(raw).length > COMMENT_BODY_MAX)
    return `Use at most ${COMMENT_BODY_MAX.toLocaleString('en-US')} characters.`
  // Control characters other than tab and line breaks, and lone surrogates (Character.getType CONTROL = Cc).
  if (/[\p{Cc}\p{Cs}]/u.test(raw.replace(/[\t\n\r]/g, ''))) return 'Do not use control characters.'
  if (strip(raw) === '') return 'Write a comment.'
  return undefined
}
