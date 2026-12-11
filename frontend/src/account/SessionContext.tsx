/* eslint-disable react-refresh/only-export-components -- the provider and its hook belong together */
import { createContext, useCallback, useContext, useEffect, useMemo, useRef, useState, type ReactNode } from 'react'
import type { Me } from '../api/accounts'
import { useApi } from '../api/ApiContext'

export type SessionState =
  | { status: 'loading' }
  | { status: 'anonymous' }
  | { status: 'signedIn'; me: Me }
  | { status: 'unknown'; error: unknown } // getSession failed (network, 5xx); rendered like anonymous

export interface SessionControl {
  state: SessionState
  /** After sign-in or sign-up; uses the response, no extra request. */
  signedIn(me: Me): void
  /** After logout, delete, reset, or a 401 on a session-required call. */
  signedOut(): void
  /** Re-fetch; aborts any in-flight fetch. */
  refresh(): void
}

const SessionContext = createContext<SessionControl | undefined>(undefined)

export function SessionProvider({ children }: { children: ReactNode }): ReactNode {
  const { accounts } = useApi()
  const [state, setState] = useState<SessionState>({ status: 'loading' })
  const inFlight = useRef<AbortController | undefined>(undefined)

  const abortInFlight = useCallback(() => {
    inFlight.current?.abort()
    inFlight.current = undefined
  }, [])

  const refresh = useCallback(() => {
    abortInFlight()
    const controller = new AbortController()
    inFlight.current = controller
    accounts.getSession(controller.signal).then(
      (me) => {
        if (controller.signal.aborted) return
        setState(me ? { status: 'signedIn', me } : { status: 'anonymous' })
      },
      (error: unknown) => {
        if (controller.signal.aborted) return
        // A failed re-check does not forget a known sign-in (e.g. a network blip after a failed logout keeps the
        // Sign out button); only an unknown start is shown as 'unknown'.
        setState((prev) => (prev.status === 'signedIn' ? prev : { status: 'unknown', error }))
      },
    )
  }, [accounts, abortInFlight])

  const signedIn = useCallback(
    (me: Me) => {
      abortInFlight()
      setState({ status: 'signedIn', me })
    },
    [abortInFlight],
  )

  const signedOut = useCallback(() => {
    abortInFlight()
    setState({ status: 'anonymous' })
  }, [abortInFlight])

  useEffect(() => {
    refresh()
    return abortInFlight
  }, [refresh, abortInFlight])

  const value = useMemo(() => ({ state, signedIn, signedOut, refresh }), [state, signedIn, signedOut, refresh])
  return <SessionContext value={value}>{children}</SessionContext>
}

export function useSession(): SessionControl {
  const session = useContext(SessionContext)
  if (!session) throw new Error('useSession must be used inside a SessionProvider')
  return session
}
