import { useCallback } from 'react'
import { useNavigate } from 'react-router'
import { signInPath } from './paths'
import { useSession } from './SessionContext'

/** For a 401 on a call that needs a session: forget the session and send the user to sign in, then back to `here`. */
export function useSessionEnded(): (here: string) => void {
  const session = useSession()
  const navigate = useNavigate()
  return useCallback(
    (here: string) => {
      session.signedOut()
      void navigate(signInPath(here), { replace: true, state: { notice: 'Your session has ended. Sign in again.' } })
    },
    [session, navigate],
  )
}
