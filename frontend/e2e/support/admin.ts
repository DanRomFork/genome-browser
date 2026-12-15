import { compose } from './stack.ts'

/** Hides a comment with the real admin CLI (`comment hide`), as a moderator would. */
export function hideComment(commentId: string): void {
  compose(['run', '--rm', '-T', 'cli', 'genome-browser', 'comment', 'hide', '--id', commentId], {
    captureStdout: true,
    timeoutMs: 120_000,
  })
}
