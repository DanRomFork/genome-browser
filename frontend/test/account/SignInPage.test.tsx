// @vitest-environment jsdom
import { act, render, screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { MemoryRouter, Route, Routes, useLocation, useNavigate } from 'react-router'
import { describe, expect, it, vi } from 'vitest'
import SignInPage from '../../src/account/SignInPage'
import { SessionProvider, useSession } from '../../src/account/SessionContext'
import type { AccountsApi, Me } from '../../src/api/accounts'
import { ApiProvider, type Api } from '../../src/api/ApiContext'
import { ApiFailure } from '../../src/api/errors'
import { fakeAccounts, fakeComments } from '../support/fakeApi'

const ann: Me = { email: 'ann@example.org', display_name: 'Ann', created_at: '2026-12-06T10:00:00Z' }

function SessionState() {
  const { state } = useSession()
  return <output data-testid="session">{state.status}</output>
}

function Where() {
  const location = useLocation()
  const navigate = useNavigate()
  return (
    <>
      <output data-testid="where">{location.pathname + location.search}</output>
      <button
        type="button"
        onClick={() => {
          void navigate(-1)
        }}
      >
        back
      </button>
    </>
  )
}

function renderPage(
  accounts: Partial<AccountsApi>,
  entry: string | { pathname: string; search?: string; state?: unknown } = '/signin',
  history: string[] = [],
) {
  const api: Api = {
    comments: fakeComments(),
    accounts: fakeAccounts(accounts),
    catalog: { listAssemblies: () => Promise.resolve([]), getJBrowseConfig: () => Promise.reject(new Error('unused')) },
  }
  return render(
    <ApiProvider api={api}>
      <SessionProvider>
        <MemoryRouter initialEntries={[...history, entry]} initialIndex={history.length}>
          <Where />
          <SessionState />
          <Routes>
            <Route path="/signin" element={<SignInPage />} />
            <Route path="*" element={<p>landed</p>} />
          </Routes>
        </MemoryRouter>
      </SessionProvider>
    </ApiProvider>,
  )
}

const where = () => screen.getByTestId('where').textContent
const email = () => screen.getByLabelText('Email')
const password = () => screen.getByLabelText('Password')

async function fill(user: ReturnType<typeof userEvent.setup>, e: string, p: string) {
  await user.type(email(), e)
  await user.type(password(), p)
}

describe('SignInPage form', () => {
  it('has labelled email and password fields with the right types and autocomplete', async () => {
    renderPage({})
    await screen.findByRole('heading', { level: 2, name: 'Sign in' })
    expect(email().getAttribute('type')).toBe('email')
    expect(email().getAttribute('autocomplete')).toBe('username')
    expect(password().getAttribute('type')).toBe('password')
    expect(password().getAttribute('autocomplete')).toBe('current-password')
    expect(screen.getByRole('button', { name: 'Sign in' })).toBeTruthy()
  })

  it('explains the reset and invitation policy and sets the title', async () => {
    renderPage({})
    expect(await screen.findByText(/Ask an administrator for a reset link/)).toBeTruthy()
    expect(screen.getByText('Accounts are by invitation only.')).toBeTruthy()
    await waitFor(() => {
      expect(document.title).toBe('Sign in · Genome Browser')
    })
  })

  it('Show password toggles the input type', async () => {
    const user = userEvent.setup()
    renderPage({})
    const toggle = await screen.findByRole('checkbox', { name: 'Show password' })
    expect(password().getAttribute('type')).toBe('password')
    await user.click(toggle)
    expect(password().getAttribute('type')).toBe('text')
    await user.click(toggle)
    expect(password().getAttribute('type')).toBe('password')
  })

  it('shows a notice from location.state, and ignores a non-string one', async () => {
    const { unmount } = renderPage({}, { pathname: '/signin', state: { notice: 'Your password was changed.' } })
    expect((await screen.findByText('Your password was changed.')).getAttribute('role')).toBe('status')
    unmount()
    renderPage({}, { pathname: '/signin', state: { notice: { evil: 1 } } })
    await screen.findByRole('heading', { level: 2, name: 'Sign in' })
    expect(screen.queryByText(/evil/)).toBeNull()
    expect(screen.queryByText('[object Object]')).toBeNull()
  })

  it('empty fields: both field errors, aria-invalid, described by the error, focus on Email, no alert, nothing sent', async () => {
    const user = userEvent.setup()
    const logIn = vi.fn(() => Promise.resolve(ann))
    renderPage({ logIn })
    await user.click(await screen.findByRole('button', { name: 'Sign in' }))
    expect(logIn).not.toHaveBeenCalled()
    for (const [input, text] of [
      [email(), 'Enter your email.'],
      [password(), 'Enter your password.'],
    ] as const) {
      expect(input.getAttribute('aria-invalid')).toBe('true')
      const id = input.getAttribute('aria-describedby') ?? ''
      expect(id).not.toBe('')
      expect(document.getElementById(id)?.textContent).toBe(text)
    }
    expect(document.activeElement).toBe(email())
    expect(screen.queryByRole('alert')).toBeNull()
  })

  it('a spaces-only email with a password: only the email error, focus on Email', async () => {
    const user = userEvent.setup()
    const logIn = vi.fn(() => Promise.resolve(ann))
    renderPage({ logIn })
    await user.type(await screen.findByLabelText('Email'), '   ')
    await user.type(password(), 'a password')
    await user.click(screen.getByRole('button', { name: 'Sign in' }))
    expect(logIn).not.toHaveBeenCalled()
    expect(screen.getByText('Enter your email.')).toBeTruthy()
    expect(screen.queryByText('Enter your password.')).toBeNull()
    expect(email().getAttribute('aria-invalid')).toBe('true')
    expect(password().getAttribute('aria-invalid')).toBeNull()
    expect(document.activeElement).toBe(email())
  })

  it('an email with an empty password: only the password error, focus on Password', async () => {
    const user = userEvent.setup()
    const logIn = vi.fn(() => Promise.resolve(ann))
    renderPage({ logIn })
    await user.type(await screen.findByLabelText('Email'), 'ann@example.org')
    await user.click(screen.getByRole('button', { name: 'Sign in' }))
    expect(logIn).not.toHaveBeenCalled()
    expect(screen.getByText('Enter your password.')).toBeTruthy()
    expect(screen.queryByText('Enter your email.')).toBeNull()
    expect(document.activeElement).toBe(password())
  })

  it('every empty submit moves focus back to the first missing field', async () => {
    const user = userEvent.setup()
    renderPage({})
    const button = await screen.findByRole('button', { name: 'Sign in' })
    await user.click(button)
    expect(document.activeElement).toBe(email())
    button.focus()
    expect(document.activeElement).toBe(button)
    await user.click(button)
    expect(document.activeElement).toBe(email())
  })

  it('field errors clear once the fields are filled and submitted', async () => {
    const user = userEvent.setup()
    renderPage({ logIn: () => Promise.resolve(ann) })
    await user.click(await screen.findByRole('button', { name: 'Sign in' }))
    await fill(user, 'ann@example.org', 'pw')
    await user.click(screen.getByRole('button', { name: 'Sign in' }))
    await screen.findByText('landed')
  })

  it('a server alert is cleared by a following empty submit', async () => {
    const user = userEvent.setup()
    const logIn = vi.fn(() => Promise.reject(new ApiFailure(401, 'x', 'unauthenticated')))
    renderPage({ logIn })
    await screen.findByRole('heading', { level: 2, name: 'Sign in' })
    await fill(user, 'ann@example.org', 'pw')
    await user.click(screen.getByRole('button', { name: 'Sign in' }))
    await screen.findByRole('alert')
    await user.click(screen.getByRole('button', { name: 'Sign in' }))
    expect(screen.queryByRole('alert')).toBeNull()
    expect(screen.getByText('Enter your password.')).toBeTruthy()
    expect(logIn).toHaveBeenCalledTimes(1)
  })

  it('names the inputs email and password for password managers', async () => {
    renderPage({})
    await screen.findByRole('heading', { level: 2, name: 'Sign in' })
    expect(email().getAttribute('name')).toBe('email')
    expect(password().getAttribute('name')).toBe('password')
  })
})

describe('SignInPage success', () => {
  it('calls logIn once with the trimmed email, signs in, and replaces /signin with next', async () => {
    const user = userEvent.setup()
    const logIn = vi.fn(() => Promise.resolve(ann))
    renderPage({ logIn }, '/signin?next=%2F%3Fassembly%3DGCF_1%26loc%3DNC_1%253A1..50', ['/start'])
    await screen.findByRole('heading', { level: 2, name: 'Sign in' })
    await fill(user, '  ann@example.org  ', 'a long passphrase')
    await user.click(screen.getByRole('button', { name: 'Sign in' }))
    await screen.findByText('landed')
    expect(logIn).toHaveBeenCalledTimes(1)
    expect(logIn).toHaveBeenCalledWith('ann@example.org', 'a long passphrase')
    expect(where()).toBe('/?assembly=GCF_1&loc=NC_1%3A1..50')
    // replace: Back leaves the sign-in page behind
    await user.click(screen.getByRole('button', { name: 'back' }))
    expect(where()).toBe('/start')
  })

  it('goes to / when there is no next', async () => {
    const user = userEvent.setup()
    renderPage({ logIn: () => Promise.resolve(ann) })
    await screen.findByRole('heading', { level: 2, name: 'Sign in' })
    await fill(user, 'ann@example.org', 'pw')
    await user.click(screen.getByRole('button', { name: 'Sign in' }))
    await screen.findByText('landed')
    expect(where()).toBe('/')
  })

  it.each([
    '//evil.com',
    '/..//evil.com',
    '/.//evil.com',
    'https://evil.com',
    'javascript:alert(1)',
    '/signin',
    '/SignIn/',
  ])('an unsafe or auth next (%j) lands on /', async (next) => {
    const user = userEvent.setup()
    renderPage({ logIn: () => Promise.resolve(ann) }, `/signin?next=${encodeURIComponent(next)}`)
    await screen.findByRole('heading', { level: 2, name: 'Sign in' })
    await fill(user, 'ann@example.org', 'pw')
    await user.click(screen.getByRole('button', { name: 'Sign in' }))
    await screen.findByText('landed')
    expect(where()).toBe('/')
  })

  it('already signed in: redirected to next without showing the form or calling logIn', async () => {
    const logIn = vi.fn(() => Promise.resolve(ann))
    renderPage({ getSession: () => Promise.resolve(ann), logIn }, '/signin?next=%2Ft%2F1%23c2', ['/start'])
    await screen.findByText('landed')
    expect(where()).toBe('/t/1')
    expect(screen.queryByLabelText('Email')).toBeNull()
    expect(logIn).not.toHaveBeenCalled()
  })

  it('already signed in with an unsafe next: redirected to /', async () => {
    renderPage({ getSession: () => Promise.resolve(ann) }, '/signin?next=%2F%2Fevil.com')
    await screen.findByText('landed')
    expect(where()).toBe('/')
  })

  it('a double submit makes one call and disables the button while in flight', async () => {
    const user = userEvent.setup()
    let finish!: (me: Me) => void
    const logIn = vi.fn(
      () =>
        new Promise<Me>((resolve) => {
          finish = resolve
        }),
    )
    renderPage({ logIn })
    await screen.findByRole('heading', { level: 2, name: 'Sign in' })
    await fill(user, 'ann@example.org', 'pw')
    await user.type(password(), '{Enter}')
    await user.type(password(), '{Enter}')
    const button = screen.getByRole('button', { name: 'Signing in…' })
    expect((button as HTMLButtonElement).disabled).toBe(true)
    expect(logIn).toHaveBeenCalledTimes(1)
    await act(async () => {
      finish(ann)
      await Promise.resolve()
    })
    await screen.findByText('landed')
    expect(logIn).toHaveBeenCalledTimes(1)
  })
})

describe('SignInPage failures', () => {
  async function failWith(error: unknown) {
    const user = userEvent.setup()
    const logIn = vi.fn(() => Promise.reject(error as Error))
    renderPage({ logIn })
    await screen.findByRole('heading', { level: 2, name: 'Sign in' })
    await fill(user, 'ann@example.org', 'wrong password')
    await user.click(screen.getByRole('button', { name: 'Sign in' }))
    const alert = await screen.findByRole('alert')
    return { alert, user, logIn }
  }

  it('401: the fixed message, never the server text; alert focused; password cleared; email kept', async () => {
    const { alert } = await failWith(new ApiFailure(401, 'No such user ann@example.org', 'unauthenticated'))
    expect(alert.textContent).toBe('Email or password is incorrect.')
    expect(document.body.textContent).not.toContain('No such user')
    expect(document.activeElement).toBe(alert)
    expect((password() as HTMLInputElement).value).toBe('')
    expect((email() as HTMLInputElement).value).toBe('ann@example.org')
    expect(screen.getByRole<HTMLButtonElement>('button', { name: 'Sign in' }).disabled).toBe(false)
    expect(where()).toBe('/signin')
  })

  it('429 with Retry-After 6', async () => {
    const { alert } = await failWith(new ApiFailure(429, 'x', 'rate_limited', { retryAfter: 6 }))
    expect(alert.textContent).toBe('Too many sign-in attempts. Try again in 6 seconds.')
  })

  it('429 without Retry-After', async () => {
    const { alert } = await failWith(new ApiFailure(429, 'x', 'rate_limited'))
    expect(alert.textContent).toBe('Too many sign-in attempts. Try again in a little while.')
  })

  it('a network failure', async () => {
    const { alert } = await failWith(new ApiFailure(0, 'Failed to fetch'))
    expect(alert.textContent).toBe('Could not reach the server. Check your connection and try again.')
  })

  it('any other failure is generic', async () => {
    const { alert } = await failWith(new ApiFailure(503, 'Database down', 'unavailable'))
    expect(alert.textContent).toBe('Something went wrong. Try again.')
  })

  it('a second failure replaces the alert and moves focus to it again; a retry can succeed', async () => {
    const user = userEvent.setup()
    const logIn = vi
      .fn<AccountsApi['logIn']>()
      .mockRejectedValueOnce(new ApiFailure(401, 'x', 'unauthenticated'))
      .mockRejectedValueOnce(new ApiFailure(0, 'offline'))
      .mockResolvedValueOnce(ann)
    renderPage({ logIn })
    await screen.findByRole('heading', { level: 2, name: 'Sign in' })
    await fill(user, 'ann@example.org', 'one')
    await user.click(screen.getByRole('button', { name: 'Sign in' }))
    expect((await screen.findByRole('alert')).textContent).toBe('Email or password is incorrect.')
    await user.type(password(), 'two')
    await user.click(screen.getByRole('button', { name: 'Sign in' }))
    await waitFor(() => {
      expect(screen.getByRole('alert').textContent).toContain('Could not reach the server')
    })
    expect(document.activeElement).toBe(screen.getByRole('alert'))
    await user.type(password(), 'three')
    await user.click(screen.getByRole('button', { name: 'Sign in' }))
    await screen.findByText('landed')
    expect(logIn).toHaveBeenCalledTimes(3)
    expect(logIn).toHaveBeenLastCalledWith('ann@example.org', 'three')
  })
})

describe('SignInPage failures repeat', () => {
  it('after an identical second failure the alert is focused again', async () => {
    const user = userEvent.setup()
    const logIn = vi.fn(() => Promise.reject(new ApiFailure(401, 'x', 'unauthenticated')))
    renderPage({ logIn })
    await screen.findByRole('heading', { level: 2, name: 'Sign in' })
    await fill(user, 'ann@example.org', 'one')
    await user.click(screen.getByRole('button', { name: 'Sign in' }))
    const alert = await screen.findByRole('alert')
    await waitFor(() => {
      expect(document.activeElement).toBe(alert)
    })
    email().focus()
    expect(document.activeElement).toBe(email())
    await user.type(password(), 'two')
    await user.click(screen.getByRole('button', { name: 'Sign in' }))
    await waitFor(() => {
      expect(logIn).toHaveBeenCalledTimes(2)
    })
    await waitFor(() => {
      expect(document.activeElement).toBe(screen.getByRole('alert'))
    })
    expect(screen.getByRole('alert').textContent).toBe('Email or password is incorrect.')
  })
})

describe('SignInPage while pending', () => {
  it('has aria-busy and a polite live region saying Signing in…', async () => {
    const user = userEvent.setup()
    renderPage({ logIn: () => new Promise<Me>(() => undefined) })
    await screen.findByRole('heading', { level: 2, name: 'Sign in' })
    const form = document.querySelector('form')
    expect(form?.getAttribute('aria-busy')).toBe('false')
    await fill(user, 'ann@example.org', 'pw')
    await user.click(screen.getByRole('button', { name: 'Sign in' }))
    await waitFor(() => {
      expect(form?.getAttribute('aria-busy')).toBe('true')
    })
    const live = document.querySelector('[aria-live="polite"]')
    expect(live?.textContent).toBe('Signing in…')
  })

  it('a pending success after the page unmounts still signs the session in but does not navigate', async () => {
    const user = userEvent.setup()
    let finish!: (me: Me) => void
    const logIn = vi.fn(
      () =>
        new Promise<Me>((resolve) => {
          finish = resolve
        }),
    )
    renderPage({ logIn }, '/signin?next=%2Felsewhere', ['/start'])
    await screen.findByRole('heading', { level: 2, name: 'Sign in' })
    await waitFor(() => {
      expect(screen.getByTestId('session').textContent).toBe('anonymous')
    })
    await fill(user, 'ann@example.org', 'pw')
    await user.click(screen.getByRole('button', { name: 'Sign in' }))
    await waitFor(() => {
      expect(logIn).toHaveBeenCalledTimes(1)
    })
    await user.click(screen.getByRole('button', { name: 'back' }))
    await screen.findByText('landed')
    expect(where()).toBe('/start')
    await act(async () => {
      finish(ann)
      await Promise.resolve()
    })
    expect(screen.getByTestId('session').textContent).toBe('signedIn')
    expect(where()).toBe('/start')
  })
})
