import { useEffect, useRef, useState, type SubmitEvent } from 'react'
import { Link, useLocation, useNavigate } from 'react-router'
import { useApi } from '../api/ApiContext'
import { FormAlert, PasswordField } from './fields'
import { resetFailureMessage } from './messages'
import { PASSWORD_MIN, newPasswordProblem } from './rules'
import { useSession } from './SessionContext'
import { clearDrafts } from '../comments/draftStore'
import { useSubmitting } from './useSubmitting'

// The reset link is /reset-password#token=<token>; the fragment never reaches the server. Same format as SecretToken.
const TOKEN_PATTERN = /^[A-Za-z0-9_-]{43}$/

function resetTokenFrom(hash: string): string | undefined {
  const token = new URLSearchParams(hash.slice(1)).get('token')
  return token !== null && TOKEN_PATTERN.test(token) ? token : undefined
}

export default function ResetPasswordPage() {
  const { accounts } = useApi()
  const session = useSession()
  const navigate = useNavigate()
  const { hash } = useLocation()
  const resetToken = resetTokenFrom(hash)
  const [password, setPassword] = useState('')
  const [passwordError, setPasswordError] = useState<string | undefined>(undefined)
  const [error, setError] = useState<string | undefined>(undefined)
  const [failures, setFailures] = useState(0)
  const alertRef = useRef<HTMLDivElement>(null)
  const passwordRef = useRef<HTMLInputElement>(null)
  const mounted = useRef(false)
  const { submitting, guard } = useSubmitting()

  useEffect(() => {
    mounted.current = true
    return () => {
      mounted.current = false
    }
  }, [])

  useEffect(() => {
    if (failures > 0) alertRef.current?.focus()
  }, [failures])

  const title = <title>Reset password · Genome Browser</title>

  if (resetToken === undefined) {
    return (
      <>
        {title}
        <h2>Reset password</h2>
        <p>
          This page needs a reset link from an administrator. Open the link you were sent, in full, or ask for a new
          one.
        </p>
        <p>
          <Link to="/signin">Sign in</Link>
        </p>
      </>
    )
  }

  function submit(event: SubmitEvent<HTMLFormElement>) {
    event.preventDefault()
    if (resetToken === undefined) return
    const problem = newPasswordProblem(password)
    setPasswordError(problem)
    if (problem !== undefined) {
      setError(undefined)
      passwordRef.current?.focus()
      return
    }
    void guard(async () => {
      setError(undefined)
      try {
        await accounts.resetPassword(resetToken, password)
      } catch (e) {
        setError(resetFailureMessage(e))
        setFailures((n) => n + 1)
        return
      }
      // The server ended the reset account's sessions, usually this browser's. Show signed out at once, then re-check:
      // a visitor signed in as a different account (resetting someone else's link) stays signed in.
      clearDrafts()
      session.signedOut()
      session.refresh()
      // Replacing the entry drops the reset fragment from history.
      if (mounted.current)
        void navigate('/signin', {
          replace: true,
          state: { notice: 'Your password has been changed. Sign in with your new password.' },
        })
    })
  }

  return (
    <>
      {title}
      <h2>Reset password</h2>
      <form noValidate onSubmit={submit} aria-busy={submitting}>
        {error !== undefined && <FormAlert ref={alertRef}>{error}</FormAlert>}
        <PasswordField
          label="New password"
          name="new_password"
          ref={passwordRef}
          value={password}
          onChange={setPassword}
          autoComplete="new-password"
          hint={`At least ${String(PASSWORD_MIN)} characters`}
          error={passwordError}
        />
        <button type="submit" disabled={submitting}>
          {submitting ? 'Saving…' : 'Set new password'}
        </button>
        <div aria-live="polite" className="visually-hidden">
          {submitting ? 'Saving…' : ''}
        </div>
      </form>
    </>
  )
}
