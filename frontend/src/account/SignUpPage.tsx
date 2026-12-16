import { useEffect, useRef, useState, type SubmitEvent } from 'react'
import { Link, useLocation, useNavigate } from 'react-router'
import { useApi } from '../api/ApiContext'
import { Field, FormAlert, PasswordField } from './fields'
import { signUpFailureMessage } from './messages'
import { PASSWORD_MIN, displayNameProblem, emailProblem, newPasswordProblem, strip } from './rules'
import { useSession } from './SessionContext'
import { clearDrafts } from '../comments/draftStore'
import { useSubmitting } from './useSubmitting'

// The invite link is /signup#invite=<token>; the fragment never reaches the server. Same format as SecretToken.
const TOKEN_PATTERN = /^[A-Za-z0-9_-]{43}$/

function inviteTokenFrom(hash: string): string | undefined {
  const token = new URLSearchParams(hash.slice(1)).get('invite')
  return token !== null && TOKEN_PATTERN.test(token) ? token : undefined
}

interface Problems {
  email?: string | undefined
  displayName?: string | undefined
  password?: string | undefined
  terms?: string | undefined
}

export default function SignUpPage() {
  const { accounts } = useApi()
  const session = useSession()
  const navigate = useNavigate()
  const { hash } = useLocation()
  const inviteToken = inviteTokenFrom(hash)
  const [email, setEmail] = useState('')
  const [displayName, setDisplayName] = useState('')
  const [password, setPassword] = useState('')
  const [accepted, setAccepted] = useState(false)
  const [problems, setProblems] = useState<Problems>({})
  const [error, setError] = useState<string | undefined>(undefined)
  const [failures, setFailures] = useState(0)
  const alertRef = useRef<HTMLDivElement>(null)
  const emailRef = useRef<HTMLInputElement>(null)
  const nameRef = useRef<HTMLInputElement>(null)
  const passwordRef = useRef<HTMLInputElement>(null)
  const termsRef = useRef<HTMLInputElement>(null)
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

  const title = <title>Sign up · Genome Browser</title>

  if (session.state.status === 'signedIn') {
    return (
      <>
        {title}
        <h2>Sign up</h2>
        <p>You are already signed in as {session.state.me.display_name}.</p>
        {inviteToken !== undefined && (
          <p>
            To create a new account with this invite, sign out first, then open the invite link again.{' '}
            <button
              type="button"
              disabled={submitting}
              onClick={() => {
                void guard(async () => {
                  try {
                    await accounts.logOut()
                    clearDrafts()
                    session.signedOut()
                  } catch {
                    session.refresh()
                  }
                })
              }}
            >
              Sign out
            </button>
          </p>
        )}
        <p>
          <Link to="/">Back to the genome view</Link>
        </p>
      </>
    )
  }

  if (inviteToken === undefined) {
    return (
      <>
        {title}
        <h2>Sign up</h2>
        <p>
          This page needs an invite link from an administrator. Open the link you were sent, in full, or ask for a new
          one.
        </p>
        <p>
          Already have an account? <Link to="/signin">Sign in</Link>
        </p>
      </>
    )
  }

  function submit(event: SubmitEvent<HTMLFormElement>) {
    event.preventDefault()
    if (inviteToken === undefined) return
    const found: Problems = {
      email: emailProblem(email),
      displayName: displayNameProblem(displayName),
      password: newPasswordProblem(password),
      terms: accepted ? undefined : 'Accept the terms to create an account.',
    }
    setProblems(found)
    const first = (
      [
        [found.email, emailRef],
        [found.displayName, nameRef],
        [found.password, passwordRef],
        [found.terms, termsRef],
      ] as const
    ).find(([problem]) => problem !== undefined)
    if (first) {
      setError(undefined)
      first[1].current?.focus()
      return
    }
    void guard(async () => {
      setError(undefined)
      let me
      try {
        me = await accounts.signUp({ inviteToken, email: strip(email), displayName, password, acceptTerms: true })
      } catch (e) {
        setError(signUpFailureMessage(e))
        setFailures((n) => n + 1)
        return
      }
      session.signedIn(me)
      // Replacing the entry drops the invite fragment from history.
      if (mounted.current) void navigate('/', { replace: true })
    })
  }

  return (
    <>
      {title}
      <h2>Sign up</h2>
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
          hint="The address your invite was sent to"
          error={problems.email}
        />
        <Field
          label="Display name"
          name="display_name"
          ref={nameRef}
          value={displayName}
          onChange={setDisplayName}
          autoComplete="nickname"
          hint="Shown on your comments"
          maxLength={200}
          error={problems.displayName}
        />
        <PasswordField
          label="Password"
          name="password"
          ref={passwordRef}
          value={password}
          onChange={setPassword}
          autoComplete="new-password"
          hint={`At least ${String(PASSWORD_MIN)} characters`}
          error={problems.password}
        />
        <div className="field">
          <input
            id="accept-terms"
            ref={termsRef}
            type="checkbox"
            name="accept_terms"
            checked={accepted}
            required
            aria-invalid={problems.terms !== undefined ? true : undefined}
            aria-describedby={problems.terms !== undefined ? 'accept-terms-error' : undefined}
            onChange={(e) => {
              setAccepted(e.target.checked)
            }}
          />{' '}
          <label htmlFor="accept-terms">
            I accept the{' '}
            <Link to="/terms" target="_blank" rel="noopener noreferrer">
              terms
            </Link>
            , including publishing my comments under CC BY 4.0
          </label>
          {problems.terms !== undefined && (
            <div id="accept-terms-error" className="field-error">
              {problems.terms}
            </div>
          )}
        </div>
        <button type="submit" disabled={submitting}>
          {submitting ? 'Creating account…' : 'Create account'}
        </button>
        <div aria-live="polite" className="visually-hidden">
          {submitting ? 'Creating account…' : ''}
        </div>
      </form>
      <p>
        Already have an account? <Link to="/signin">Sign in</Link>
      </p>
    </>
  )
}
