import { useEffect, useRef, useState, type SubmitEvent } from 'react'
import { useApi } from '../api/ApiContext'
import { ApiFailure } from '../api/errors'
import { FormAlert, PasswordField, UsernameField } from './fields'
import { accountFailureMessage } from './messages'
import { PASSWORD_MIN, newPasswordProblem } from './rules'
import { useSessionEnded } from './useSessionEnded'
import { useSubmitting } from './useSubmitting'

export default function ChangePasswordForm({ email }: { email: string }) {
  const { accounts } = useApi()
  const sessionEnded = useSessionEnded()
  const [current, setCurrent] = useState('')
  const [next, setNext] = useState('')
  const [currentError, setCurrentError] = useState<string | undefined>(undefined)
  const [nextError, setNextError] = useState<string | undefined>(undefined)
  const [error, setError] = useState<string | undefined>(undefined)
  const [done, setDone] = useState(false)
  const [failures, setFailures] = useState(0)
  const alertRef = useRef<HTMLDivElement>(null)
  const currentRef = useRef<HTMLInputElement>(null)
  const nextRef = useRef<HTMLInputElement>(null)
  const { submitting, guard } = useSubmitting()

  useEffect(() => {
    if (failures > 0) alertRef.current?.focus()
  }, [failures])

  function submit(event: SubmitEvent<HTMLFormElement>) {
    event.preventDefault()
    const missing = current === '' ? 'Enter your current password.' : undefined
    const problem = newPasswordProblem(next)
    setCurrentError(missing)
    setNextError(problem)
    setError(undefined)
    setDone(false)
    if (missing !== undefined || problem !== undefined) {
      ;(missing !== undefined ? currentRef : nextRef).current?.focus()
      return
    }
    void guard(async () => {
      try {
        await accounts.changePassword(current, next)
      } catch (e) {
        if (e instanceof ApiFailure && e.status === 401) {
          sessionEnded('/account')
        } else if (e instanceof ApiFailure && e.status === 403) {
          setCurrent('')
          setCurrentError('Current password is incorrect.')
          currentRef.current?.focus()
        } else if (e instanceof ApiFailure && e.status === 400) {
          setError('The new password was not accepted. Choose another one.')
          setFailures((n) => n + 1)
        } else {
          setError(accountFailureMessage(e))
          setFailures((n) => n + 1)
        }
        return
      }
      setCurrent('')
      setNext('')
      setDone(true)
    })
  }

  return (
    <section aria-labelledby="change-password-heading">
      <h3 id="change-password-heading">Change password</h3>
      <form noValidate onSubmit={submit} aria-busy={submitting}>
        {error !== undefined && <FormAlert ref={alertRef}>{error}</FormAlert>}
        <UsernameField value={email} />
        <PasswordField
          label="Current password"
          name="current_password"
          ref={currentRef}
          value={current}
          onChange={setCurrent}
          autoComplete="current-password"
          error={currentError}
        />
        <PasswordField
          label="New password"
          name="new_password"
          ref={nextRef}
          value={next}
          onChange={setNext}
          autoComplete="new-password"
          hint={`At least ${String(PASSWORD_MIN)} characters`}
          error={nextError}
        />
        <button type="submit" disabled={submitting}>
          {submitting ? 'Saving…' : 'Change password'}
        </button>
        <div aria-live="polite" className="visually-hidden">
          {submitting ? 'Saving…' : ''}
        </div>
      </form>
      <p role="status">{done ? 'Your password has been changed. Other devices have been signed out.' : ''}</p>
    </section>
  )
}
