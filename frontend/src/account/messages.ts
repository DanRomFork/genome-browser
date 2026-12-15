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

/**
 * Sign-up errors. Every 400 from POST /signup has the code invalid_request, so the cause (bad invite, other address,
 * a rule the client check missed) is not told apart; the fixed text covers them all without parsing server text.
 */
export function signUpFailureMessage(error: unknown): string {
  if (!(error instanceof ApiFailure)) return RETRYABLE
  if (error.status === 0) return 'Could not reach the server. Check your connection and try again.'
  if (error.status === 400)
    return 'Sign-up did not work. The invite link may be invalid, expired or used already, or it was issued for a different email address. Check the address you entered, or ask an administrator for a new invite.'
  if (error.status === 409) return 'An account with this email address already exists. Try signing in instead.'
  // Defensive: POST /signup is not rate limited today (nginx limits only /api/v1/login).
  if (error.status === 429) return 'Too many attempts. Try again in a little while.'
  return RETRYABLE
}

/**
 * Reset errors. A bad, expired or used link and a password-rule failure are both 400 invalid_request, told apart only by
 * the message text; the client checks the rules first, so a 400 is worded as a link problem.
 */
export function resetFailureMessage(error: unknown): string {
  if (!(error instanceof ApiFailure)) return RETRYABLE
  if (error.status === 0) return 'Could not reach the server. Check your connection and try again.'
  if (error.status === 400)
    return 'This reset link is invalid, has expired or was used already. Ask an administrator for a new link.'
  if (error.status === 429) return 'Too many attempts. Try again in a little while.'
  return RETRYABLE
}

/** "Try again in 2 minutes." style wait text for a Retry-After of up to 900 seconds. */
export function waitText(seconds: number | undefined): string {
  if (seconds === undefined || seconds <= 0) return 'a little while'
  if (seconds < 60) return `${String(seconds)} ${seconds === 1 ? 'second' : 'seconds'}`
  const minutes = Math.ceil(seconds / 60)
  return `${String(minutes)} ${minutes === 1 ? 'minute' : 'minutes'}`
}

/**
 * Errors of the change-password and delete-account forms, other than 401 (the caller ends the session) and 403
 * (the caller shows it on the password field).
 */
export function accountFailureMessage(error: unknown): string {
  if (!(error instanceof ApiFailure)) return RETRYABLE
  if (error.status === 0) return 'Could not reach the server. Check your connection and try again.'
  if (error.status === 429) return `Too many attempts. Try again in ${waitText(error.retryAfter)}.`
  return RETRYABLE
}
