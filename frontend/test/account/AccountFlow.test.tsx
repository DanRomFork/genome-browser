// @vitest-environment jsdom
import { act, render, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { useEffect } from 'react'
import { MemoryRouter, useLocation } from 'react-router'
import { describe, expect, it, vi } from 'vitest'
import App from '../../src/App'
import { SessionProvider, useSession, type SessionControl } from '../../src/account/SessionContext'
import { isSignInPath } from '../../src/account/paths'
import type { AccountsApi, Me } from '../../src/api/accounts'
import { ApiProvider, type Api } from '../../src/api/ApiContext'
import { ApiFailure } from '../../src/api/errors'
import { fakeAccounts, fakeComments } from '../support/fakeApi'

// The real App (menu, notice banner, routes, account and sign-in pages) over a fake accounts API.
const ann: Me = { email: 'ann@example.org', display_name: 'Ann', created_at: '2026-03-05T23:30:00Z' }
const ENDED = 'Your session has ended. Sign in again.'

const visited: string[] = []
const holder: { control?: SessionControl } = {}

function Probe() {
  const location = useLocation()
  const control = useSession()
  useEffect(() => {
    holder.control = control
  })
  useEffect(() => {
    visited.push(location.pathname + location.search)
  }, [location.pathname, location.search])
  return <output data-testid="where">{location.pathname + location.search}</output>
}

function renderApp(path: string | { pathname: string; state?: unknown }, accounts: Partial<AccountsApi> = {}) {
  visited.length = 0
  const api: Api = {
    comments: fakeComments(),
    accounts: fakeAccounts({ getSession: () => Promise.resolve(ann), ...accounts }),
    catalog: {
      listAssemblies: () => new Promise(() => undefined),
      getJBrowseConfig: () => Promise.reject(new Error('unused')),
    },
  }
  return render(
    <ApiProvider api={api}>
      <SessionProvider>
        <MemoryRouter initialEntries={[path]}>
          <Probe />
          <App />
        </MemoryRouter>
      </SessionProvider>
    </ApiProvider>,
  )
}

const where = () => screen.getByTestId('where').textContent
const noticeText = (text: string) => screen.queryAllByText(text)

describe('signing out on /account', () => {
  it('lands on / and never visits /signin', async () => {
    const user = userEvent.setup()
    renderApp('/account', { logOut: () => Promise.resolve() })
    await screen.findByRole('heading', { level: 2, name: 'Account' })
    await user.click(
      within(screen.getByRole('navigation', { name: 'Account' })).getByRole('button', { name: 'Sign out' }),
    )
    await screen.findByRole('link', { name: 'Sign in' })
    await waitFor(() => {
      expect(where()).toBe('/')
    })
    expect(visited.some((v) => v.startsWith('/signin'))).toBe(false)
  })
})

describe('a 401 on change password', () => {
  it('lands on /signin?next=%2Faccount with the session-ended notice visible once, never without it', async () => {
    const user = userEvent.setup()
    renderApp('/account', { changePassword: () => Promise.reject(new ApiFailure(401, 'x', 'unauthenticated')) })
    await screen.findByRole('heading', { level: 3, name: 'Change password' })
    await user.type(screen.getByLabelText('Current password'), 'old passphrase')
    await user.type(screen.getByLabelText('New password'), 'a new passphrase')
    await user.click(screen.getByRole('button', { name: 'Change password' }))
    await screen.findByRole('heading', { level: 2, name: 'Sign in' })
    expect(where()).toBe('/signin?next=%2Faccount')
    expect(noticeText(ENDED)).toHaveLength(1)
    expect(document.title).toBe('Sign in · Genome Browser')
    // Exactly one sign-in entry was ever shown, and it had the notice. visited is filled by an effect, which can run
    // after the heading is found on a busy machine, so wait for it.
    await waitFor(() => {
      expect(visited.filter((v) => v.startsWith('/signin'))).toEqual(['/signin?next=%2Faccount'])
    })
  })
})

describe('a 401 on delete', () => {
  it('also lands on sign-in with the notice', async () => {
    const user = userEvent.setup()
    renderApp('/account', { deleteMe: () => Promise.reject(new ApiFailure(401, 'x', 'unauthenticated')) })
    const section = (await screen.findByRole('heading', { level: 3, name: 'Delete account' })).closest('section')
    if (!section) throw new Error('no delete section')
    await user.type(within(section).getByLabelText('Password', { exact: true }), 'pw')
    await user.click(within(section).getByRole('button', { name: 'Delete my account' }))
    await screen.findByRole('heading', { level: 2, name: 'Sign in' })
    expect(where()).toBe('/signin?next=%2Faccount')
    expect(noticeText(ENDED)).toHaveLength(1)
  })
})

describe('the session ending by itself on /account', () => {
  it('shows "You are signed out" with a sign-in link instead of redirecting', async () => {
    const getSession = vi.fn<() => Promise<Me | undefined>>()
    getSession.mockResolvedValueOnce(ann).mockResolvedValue(undefined)
    renderApp('/account', { getSession })
    await screen.findByRole('heading', { level: 2, name: 'Account' })
    act(() => {
      holder.control?.refresh()
    })
    await screen.findByText(/You are signed out\./)
    expect(where()).toBe('/account')
    const link = within(screen.getByRole('main')).getByRole('link', { name: 'Sign in' })
    expect(link.getAttribute('href')).toBe('/signin?next=%2Faccount')
    expect(screen.queryByRole('heading', { level: 3, name: 'Change password' })).toBeNull()
    expect(visited.some((v) => v.startsWith('/signin'))).toBe(false)
  })
})

describe('arriving without a session', () => {
  it('is redirected to sign-in with next=/account', async () => {
    renderApp('/account', { getSession: () => Promise.resolve(undefined) })
    await screen.findByRole('heading', { level: 2, name: 'Sign in' })
    expect(where()).toBe('/signin?next=%2Faccount')
  })
})

describe('Notice on the sign-in page, in any spelling', () => {
  it.each(['/signin', '/SignIn', '/signin/', '/SIGNIN/'])(
    "%s: one banner (the page's own), state not consumed",
    async (path) => {
      renderApp(
        { pathname: path, state: { notice: 'Your password has been changed. Sign in with your new password.' } },
        {
          getSession: () => Promise.resolve(undefined),
        },
      )
      await screen.findByRole('heading', { level: 2, name: 'Sign in' })
      expect(noticeText('Your password has been changed. Sign in with your new password.')).toHaveLength(1)
      expect(document.querySelector('.notice')).toBeNull()
    },
  )

  it('isSignInPath is case-insensitive and ignores trailing slashes, and nothing else', () => {
    for (const p of ['/signin', '/SignIn', '/signin/', '/SIGNIN//']) expect(isSignInPath(p)).toBe(true)
    for (const p of ['/', '/signinx', '/signin/help', '/signup', '/account']) expect(isSignInPath(p)).toBe(false)
  })
})

describe('Delete 400 and Change password 400', () => {
  it('a delete 400 shows the generic text', async () => {
    const user = userEvent.setup()
    renderApp('/account', { deleteMe: () => Promise.reject(new ApiFailure(400, 'bad', 'invalid_request')) })
    const section = (await screen.findByRole('heading', { level: 3, name: 'Delete account' })).closest('section')
    if (!section) throw new Error('no delete section')
    await user.type(within(section).getByLabelText('Password', { exact: true }), 'pw')
    await user.click(within(section).getByRole('button', { name: 'Delete my account' }))
    expect((await within(section).findByRole('alert')).textContent).toBe('Something went wrong. Try again.')
  })

  it('a change-password 400 shows the fixed "not accepted" alert, focused', async () => {
    const user = userEvent.setup()
    renderApp('/account', { changePassword: () => Promise.reject(new ApiFailure(400, 'bad', 'invalid_request')) })
    await screen.findByRole('heading', { level: 3, name: 'Change password' })
    await user.type(screen.getByLabelText('Current password'), 'old passphrase')
    await user.type(screen.getByLabelText('New password'), 'a new passphrase')
    await user.click(screen.getByRole('button', { name: 'Change password' }))
    const alert = await screen.findByRole('alert')
    expect(alert.textContent).toBe('The new password was not accepted. Choose another one.')
    await waitFor(() => {
      expect(document.activeElement).toBe(alert)
    })
    expect(document.body.textContent).not.toContain('bad')
  })
})
