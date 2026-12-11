import { ApiFailure } from '../api/errors'

const RETRYABLE = 'Something went wrong. Try again.'

/** Sign-in errors; the text never depends on the server's message, so it cannot reveal whether an account exists. */
export function signInFailureMessage(error: unknown): string {
  if (!(error instanceof ApiFailure)) return RETRYABLE
  if (error.status === 0) return 'Could not reach the server. Check your connection and try again.'
  if (error.status === 401) return 'Email or password is incorrect.'
  if (error.status === 429) {
    const seconds = error.retryAfter
    return seconds === undefined || seconds <= 0
      ? 'Too many sign-in attempts. Try again in a little while.'
      : `Too many sign-in attempts. Try again in ${String(seconds)} ${seconds === 1 ? 'second' : 'seconds'}.`
  }
  return RETRYABLE
}
