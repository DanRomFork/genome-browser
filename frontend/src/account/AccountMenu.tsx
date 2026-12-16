import { useRef } from 'react'
import { Link, useLocation, useNavigate } from 'react-router'
import { useApi } from '../api/ApiContext'
import { signInPath } from './paths'
import { useSession } from './SessionContext'
import { clearDrafts } from '../comments/draftStore'

export default function AccountMenu() {
  const { accounts } = useApi()
  const session = useSession()
  const { state } = session
  const { pathname, search } = useLocation()
  const navigate = useNavigate()
  const signingOut = useRef(false)

  if (state.status === 'loading') return null

  if (state.status !== 'signedIn') {
    return (
      <nav className="account-menu" aria-label="Account">
        <Link to={signInPath(pathname + search)}>Sign in</Link>
      </nav>
    )
  }

  function signOut() {
    if (signingOut.current) return
    signingOut.current = true
    accounts.logOut().then(
      () => {
        signingOut.current = false
        clearDrafts()
        if (pathname === '/account') void navigate('/')
        session.signedOut()
      },
      () => {
        signingOut.current = false
        session.refresh()
      },
    )
  }

  return (
    <nav className="account-menu" aria-label="Account">
      <span>{state.me.display_name}</span>
      <Link to="/account">Account</Link>
      <button type="button" onClick={signOut}>
        Sign out
      </button>
    </nav>
  )
}
