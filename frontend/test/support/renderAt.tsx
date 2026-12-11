/* eslint-disable react-refresh/only-export-components -- a test helper file: one render function and a fixture */
import { useEffect } from 'react'
import { render } from '@testing-library/react'
import { MemoryRouter, Route, Routes, useLocation } from 'react-router'
import { SessionProvider, useSession } from '../../src/account/SessionContext'
import type { AccountsApi, Me } from '../../src/api/accounts'
import { ApiProvider, type Api } from '../../src/api/ApiContext'
import { fakeAccounts, fakeComments } from './fakeApi'

export const ann: Me = { email: 'ann@example.org', display_name: 'Ann', created_at: '2026-03-05T23:30:00Z' }

/** Every pathname the router showed since the last renderAt, in order. */
export const visited: string[] = []

function Probe() {
  const location = useLocation()
  const { state } = useSession()
  useEffect(() => {
    if (visited.at(-1) !== location.pathname) visited.push(location.pathname)
  }, [location.pathname])
  const notice = (location.state as { notice?: string } | null)?.notice ?? ''
  return (
    <>
      <output data-testid="where">{location.pathname + location.search + location.hash}</output>
      <output data-testid="notice">{notice}</output>
      <output data-testid="session">{state.status}</output>
    </>
  )
}

/** Renders `element` at `path` with a session, a router and a probe of location, notice and session state. */
export function renderAt(
  path: string,
  element: React.ReactNode,
  accounts: Partial<AccountsApi> = {},
  routes: Record<string, React.ReactNode> = {},
) {
  visited.length = 0
  const api: Api = {
    comments: fakeComments(),
    accounts: fakeAccounts({ getSession: () => Promise.resolve(ann), ...accounts }),
    catalog: { listAssemblies: () => Promise.resolve([]), getJBrowseConfig: () => Promise.reject(new Error('unused')) },
  }
  return render(
    <ApiProvider api={api}>
      <SessionProvider>
        <MemoryRouter initialEntries={[path]}>
          <Probe />
          <Routes>
            <Route path={path.split('?')[0] ?? path} element={element} />
            {Object.entries(routes).map(([p, e]) => (
              <Route key={p} path={p} element={e} />
            ))}
            <Route path="*" element={<p>elsewhere</p>} />
          </Routes>
        </MemoryRouter>
      </SessionProvider>
    </ApiProvider>,
  )
}
