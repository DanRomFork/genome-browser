import { useEffect, useRef, useState, type SubmitEvent } from 'react'
import { useNavigate } from 'react-router'
import { useApi } from '../api/ApiContext'
import { ApiFailure } from '../api/errors'
import { FormAlert, PasswordField } from './fields'
import { accountFailureMessage } from './messages'
import { useSession } from './SessionContext'
import { clearDrafts } from '../comments/draftStore'
import { useSessionEnded } from './useSessionEnded'
import { useSubmitting } from './useSubmitting'

export default function DeleteAccountForm() {
  const { accounts } = useApi()
  const session = useSession()
  const navigate = useNavigate()
  const sessionEnded = useSessionEnded()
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

  function submit(event: SubmitEvent<HTMLFormElement>) {
    event.preventDefault()
    setError(undefined)
    if (password === '') {
      setPasswordError('Enter your password to delete your account.')
      passwordRef.current?.focus()
      return
    }
    setPasswordError(undefined)
    void guard(async () => {
      try {
        await accounts.deleteMe(password)
      } catch (e) {
        if (e instanceof ApiFailure && e.status === 401) {
          sessionEnded('/account')
        } else if (e instanceof ApiFailure && e.status === 403) {
          setPassword('')
          setPasswordError('Password is incorrect.')
          passwordRef.current?.focus()
        } else {
          setError(accountFailureMessage(e))
          setFailures((n) => n + 1)
        }
        return
      }
      // The account page does not redirect when the session ends on it, so this navigation decides where the user lands.
      if (mounted.current) void navigate('/', { replace: true, state: { notice: 'Your account has been deleted.' } })
      clearDrafts()
      session.signedOut()
    })
  }

  return (
    <section aria-labelledby="delete-account-heading">
      <h3 id="delete-account-heading">Delete account</h3>
      <p>
        Your comments stay on the site and are shown as written by &quot;deleted user&quot;. They remain published under
        CC BY 4.0. This cannot be undone.
      </p>
      <form noValidate onSubmit={submit} aria-busy={submitting}>
        {error !== undefined && <FormAlert ref={alertRef}>{error}</FormAlert>}
        <PasswordField
          label="Password"
          name="password"
          ref={passwordRef}
          value={password}
          onChange={setPassword}
          autoComplete="current-password"
          error={passwordError}
        />
        <button type="submit" className="danger" disabled={submitting}>
          {submitting ? 'Deleting…' : 'Delete my account'}
        </button>
        <div aria-live="polite" className="visually-hidden">
          {submitting ? 'Deleting…' : ''}
        </div>
      </form>
    </section>
  )
}
