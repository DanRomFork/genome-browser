import { useEffect, useRef, useState, type SubmitEvent } from 'react'
import { Navigate, useLocation, useNavigate, useSearchParams } from 'react-router'
import { useApi } from '../api/ApiContext'
import { Field, FormAlert, PasswordField } from './fields'
import { signInFailureMessage } from './messages'
import { safeReturnPath } from './paths'
import { useSession } from './SessionContext'
import { useSubmitting } from './useSubmitting'

export default function SignInPage() {
  const { accounts } = useApi()
  const session = useSession()
  const navigate = useNavigate()
  const location = useLocation()
  const [params] = useSearchParams()
  const next = safeReturnPath(params.get('next'))
  const [email, setEmail] = useState('')
  const [password, setPassword] = useState('')
  const [error, setError] = useState<string | undefined>(undefined)
  const [failures, setFailures] = useState(0)
  const [emailError, setEmailError] = useState<string | undefined>(undefined)
  const [passwordError, setPasswordError] = useState<string | undefined>(undefined)
  const alertRef = useRef<HTMLDivElement>(null)
  const emailRef = useRef<HTMLInputElement>(null)
  const passwordRef = useRef<HTMLInputElement>(null)
  const mounted = useRef(false)
  const { submitting, guard } = useSubmitting()
  const notice = noticeFrom(location.state)

  useEffect(() => {
    mounted.current = true
    return () => {
      mounted.current = false
    }
  }, [])

  // Keyed on a counter so the alert is focused again when the same text repeats.
  useEffect(() => {
    if (failures > 0) alertRef.current?.focus()
  }, [failures])

  if (session.state.status === 'signedIn') return <Navigate replace to={next} />

  function submit(event: SubmitEvent<HTMLFormElement>) {
    event.preventDefault()
    // Checked here, not by the browser (noValidate): an empty submit would spend a slot of nginx's login limit.
    const emailMissing = email.trim() === ''
    const passwordMissing = password === ''
    setEmailError(emailMissing ? 'Enter your email.' : undefined)
    setPasswordError(passwordMissing ? 'Enter your password.' : undefined)
    if (emailMissing || passwordMissing) {
      setError(undefined)
      ;(emailMissing ? emailRef : passwordRef).current?.focus()
      return
    }
    void guard(async () => {
      setError(undefined)
      let me
      try {
        me = await accounts.logIn(email.trim(), password)
      } catch (e) {
        setPassword('')
        setError(signInFailureMessage(e))
        setFailures((n) => n + 1)
        return
      }
      session.signedIn(me)
      if (mounted.current) void navigate(next, { replace: true })
    })
  }

  return (
    <>
      <title>Sign in · Genome Browser</title>
      <h2>Sign in</h2>
      {notice !== undefined && <p role="status">{notice}</p>}
      <form noValidate onSubmit={submit} aria-busy={submitting}>
        {error !== undefined && <FormAlert ref={alertRef}>{error}</FormAlert>}
        <Field
          label="Email"
          type="email"
          name="email"
          ref={emailRef}
          value={email}
          onChange={setEmail}
          autoComplete="username"
          error={emailError}
        />
        <PasswordField
          label="Password"
          name="password"
          ref={passwordRef}
          value={password}
          onChange={setPassword}
          autoComplete="current-password"
          error={passwordError}
        />
        <button type="submit" disabled={submitting}>
          {submitting ? 'Signing in…' : 'Sign in'}
        </button>
        <div aria-live="polite" className="visually-hidden">
          {submitting ? 'Signing in…' : ''}
        </div>
      </form>
      <p>Forgot your password? Ask an administrator for a reset link.</p>
      <p>Accounts are by invitation only.</p>
    </>
  )
}

function noticeFrom(state: unknown): string | undefined {
  if (typeof state !== 'object' || state === null || !('notice' in state)) return undefined
  return typeof state.notice === 'string' ? state.notice : undefined
}
