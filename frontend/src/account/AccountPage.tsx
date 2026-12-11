import { useState } from 'react'
import { Link, Navigate } from 'react-router'
import ChangePasswordForm from './ChangePasswordForm'
import DeleteAccountForm from './DeleteAccountForm'
import { signInPath } from './paths'
import { useSession } from './SessionContext'

export default function AccountPage() {
  const { state } = useSession()
  // Only a visitor who arrives without a session is redirected to sign-in. When the session ends on this page (sign out,
  // delete, a 401), whatever ended it navigates on, with its own notice; a redirect here would race it and win.
  const [hadSession, setHadSession] = useState(false)
  if (state.status === 'signedIn' && !hadSession) setHadSession(true)
  const title = <title>Account · Genome Browser</title>

  if (state.status === 'loading') {
    return (
      <>
        {title}
        <p role="status">Loading your account…</p>
      </>
    )
  }
  if (state.status !== 'signedIn' && hadSession) {
    return (
      <>
        {title}
        <p>
          You are signed out. <Link to={signInPath('/account')}>Sign in</Link>
        </p>
      </>
    )
  }
  if (state.status !== 'signedIn') return <Navigate replace to={signInPath('/account')} />

  const { me } = state
  return (
    <>
      {title}
      <h2>Account</h2>
      <dl>
        <dt>Display name</dt>
        <dd>{me.display_name}</dd>
        <dt>Email</dt>
        <dd>{me.email}</dd>
        <dt>Member since</dt>
        <dd>{new Date(me.created_at).toLocaleDateString('en-GB', { dateStyle: 'long', timeZone: 'UTC' })}</dd>
      </dl>
      <ChangePasswordForm email={me.email} />
      <DeleteAccountForm />
    </>
  )
}
