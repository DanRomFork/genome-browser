import { useEffect, useState } from 'react'
import { useLocation, useNavigate } from 'react-router'
import { noticeFrom } from './noticeFrom'
import { isSignInPath } from './paths'

/**
 * A one-off banner for `location.state.notice` (e.g. "Your account has been deleted."). The notice is taken out of the
 * history entry as soon as it is shown, so a reload or Back does not show it again; it stays on screen until the user
 * goes to another page. The sign-in page shows its own notices, so it is skipped there.
 */
export default function Notice() {
  const location = useLocation()
  const navigate = useNavigate()
  const [shown, setShown] = useState<{ text: string; pathname: string } | undefined>(undefined)
  const onSignIn = isSignInPath(location.pathname)
  const incoming = onSignIn ? undefined : noticeFrom(location.state)

  // Remember the notice during render (React's "adjust state when props change" pattern), then clear it from history.
  if (incoming !== undefined && (shown?.text !== incoming || shown.pathname !== location.pathname)) {
    setShown({ text: incoming, pathname: location.pathname })
  } else if (incoming === undefined && shown !== undefined && shown.pathname !== location.pathname) {
    // Left the page: forget the notice, so returning (e.g. with Back) does not show it again.
    setShown(undefined)
  }

  useEffect(() => {
    if (incoming === undefined) return
    void navigate(
      { pathname: location.pathname, search: location.search, hash: location.hash },
      { replace: true, state: null },
    )
  }, [incoming, location.pathname, location.search, location.hash, navigate])

  const text = incoming ?? (shown?.pathname === location.pathname ? shown.text : undefined)
  return text === undefined ? null : (
    <p role="status" className="notice">
      {text}
    </p>
  )
}
