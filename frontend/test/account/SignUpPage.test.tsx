// @vitest-environment jsdom
import { act, render, screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { MemoryRouter, Route, Routes, useLocation, useNavigate } from 'react-router'
import { describe, expect, it, vi } from 'vitest'
import { SessionProvider, useSession } from '../../src/account/SessionContext'
import SignUpPage from '../../src/account/SignUpPage'
import type { AccountsApi, Me } from '../../src/api/accounts'
import { ApiProvider, type Api } from '../../src/api/ApiContext'
import { ApiFailure } from '../../src/api/errors'
import { fakeAccounts, fakeComments } from '../support/fakeApi'

const TOKEN = 'A1b2C3d4E5f6G7h8I9j0K1l2M3n4O5p6Q7r8S9t0U-_'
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
      <output data-testid="where">{location.pathname + location.search + location.hash}</output>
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

function renderPage(accounts: Partial<AccountsApi>, hash = `#invite=${TOKEN}`, history: string[] = []) {
  const api: Api = {
    comments: fakeComments(),
    accounts: fakeAccounts(accounts),
    catalog: { listAssemblies: () => Promise.resolve([]), getJBrowseConfig: () => Promise.reject(new Error('unused')) },
  }
  return render(
    <ApiProvider api={api}>
      <SessionProvider>
        <MemoryRouter initialEntries={[...history, `/signup${hash}`]} initialIndex={history.length}>
          <Where />
          <SessionState />
          <Routes>
            <Route path="/signup" element={<SignUpPage />} />
            <Route path="*" element={<p>landed</p>} />
          </Routes>
        </MemoryRouter>
      </SessionProvider>
    </ApiProvider>,
  )
}

const where = () => screen.getByTestId('where').textContent
const email = () => screen.getByLabelText('Email')
const name = () => screen.getByLabelText('Display name')
const password = () => screen.getByLabelText('Password')
const terms = () => screen.getByRole<HTMLInputElement>('checkbox', { name: /I accept the/ })
const submit = (user: ReturnType<typeof userEvent.setup>) =>
  user.click(screen.getByRole('button', { name: 'Create account' }))
const errorOf = (input: HTMLElement) =>
  document.getElementById(input.getAttribute('aria-describedby')?.split(' ').at(-1) ?? '')

async function fillAll(user: ReturnType<typeof userEvent.setup>, over: Partial<Record<'e' | 'n' | 'p', string>> = {}) {
  await user.type(email(), over.e ?? 'ann@example.org')
  await user.type(name(), over.n ?? 'Ann')
  await user.type(password(), over.p ?? 'a long passphrase')
  await user.click(terms())
}

describe('invite token from the fragment', () => {
  it('a well-formed token shows the form', async () => {
    renderPage({})
    expect(await screen.findByRole('button', { name: 'Create account' })).toBeTruthy()
  })

  it.each([
    ['no fragment', ''],
    ['empty fragment', '#'],
    ['no invite key', '#token=' + TOKEN],
    ['empty value', '#invite='],
    ['too short', `#invite=${TOKEN.slice(1)}`],
    ['too long', `#invite=${TOKEN}A`],
    ['bad character', `#invite=${TOKEN.slice(0, 42)}!`],
    ['padding', `#invite=${TOKEN.slice(0, 42)}=`],
    ['standard base64 plus', `#invite=${TOKEN.slice(0, 42)}+`],
    ['standard base64 slash', `#invite=${TOKEN.slice(0, 42)}/`],
    ['a space', `#invite=${TOKEN.slice(0, 42)}%20`],
    ['the token as the key', `#${TOKEN}`],
  ])('%s: the no-invite state, no form', async (_label, hash) => {
    renderPage({}, hash)
    expect(await screen.findByText(/This page needs an invite link from an administrator/)).toBeTruthy()
    expect(screen.queryByRole('button', { name: 'Create account' })).toBeNull()
    expect(screen.queryByLabelText('Email')).toBeNull()
    expect(screen.getByRole('link', { name: 'Sign in' }).getAttribute('href')).toBe('/signin')
  })

  it('other fragment parameters do not matter', async () => {
    renderPage({}, `#utm=x&invite=${TOKEN}&y=1`)
    expect(await screen.findByRole('button', { name: 'Create account' })).toBeTruthy()
  })

  it('a URL-encoded but valid token (only - and _) is the same token', async () => {
    renderPage({}, `#invite=${encodeURIComponent(TOKEN)}`)
    expect(await screen.findByRole('button', { name: 'Create account' })).toBeTruthy()
  })

  it('a percent-encoded character that decodes to a valid one is accepted as decoded', async () => {
    const encoded = TOKEN.slice(0, 42) + '%41' // %41 = A
    renderPage({}, `#invite=${encoded}`)
    expect(await screen.findByRole('button', { name: 'Create account' })).toBeTruthy()
  })

  it('the token is not copied into the page text', async () => {
    renderPage({})
    await screen.findByRole('button', { name: 'Create account' })
    expect(document.querySelector('form')?.outerHTML).not.toContain(TOKEN)
    expect(screen.getByRole('link', { name: 'Sign in' }).getAttribute('href')).toBe('/signin')
  })

  it('a signed-in visitor sees who they are and no form, even without an invite', async () => {
    renderPage({ getSession: () => Promise.resolve(ann) }, '')
    expect(await screen.findByText('You are already signed in as Ann.')).toBeTruthy()
    expect(screen.queryByLabelText('Email')).toBeNull()
    expect(screen.getByRole('link', { name: 'Back to the genome view' }).getAttribute('href')).toBe('/')
  })

  it('a signed-in visitor with an invite sees no form either', async () => {
    renderPage({ getSession: () => Promise.resolve(ann) })
    expect(await screen.findByText('You are already signed in as Ann.')).toBeTruthy()
    expect(screen.queryByRole('button', { name: 'Create account' })).toBeNull()
  })
})

describe('signed in with an invite', () => {
  it('explains, with a Sign out button, and no form', async () => {
    renderPage({ getSession: () => Promise.resolve(ann) })
    expect(await screen.findByText(/To create a new account with this invite, sign out first/)).toBeTruthy()
    expect(screen.getByRole('button', { name: 'Sign out' })).toBeTruthy()
    expect(screen.queryByRole('button', { name: 'Create account' })).toBeNull()
  })

  it('Sign out calls logOut once and then the form appears', async () => {
    const user = userEvent.setup()
    const logOut = vi.fn(() => Promise.resolve())
    renderPage({ getSession: () => Promise.resolve(ann), logOut })
    await user.click(await screen.findByRole('button', { name: 'Sign out' }))
    expect(await screen.findByRole('button', { name: 'Create account' })).toBeTruthy()
    expect(logOut).toHaveBeenCalledTimes(1)
    expect(screen.getByTestId('session').textContent).toBe('anonymous')
    expect(where()).toBe(`/signup#invite=${TOKEN}`)
  })

  it('Sign out removes the kept comment and reply drafts', async () => {
    const user = userEvent.setup()
    sessionStorage.setItem('gb.comment-draft', '{"kept":1}')
    sessionStorage.setItem('gb.reply-draft', '{"kept":2}')
    renderPage({ getSession: () => Promise.resolve(ann), logOut: () => Promise.resolve() })
    await user.click(await screen.findByRole('button', { name: 'Sign out' }))
    await screen.findByRole('button', { name: 'Create account' })
    expect(sessionStorage.getItem('gb.comment-draft')).toBeNull()
    expect(sessionStorage.getItem('gb.reply-draft')).toBeNull()
    sessionStorage.clear()
  })

  it('a double click calls logOut once', async () => {
    const user = userEvent.setup()
    let finish!: () => void
    const logOut = vi.fn(
      () =>
        new Promise<void>((resolve) => {
          finish = resolve
        }),
    )
    renderPage({ getSession: () => Promise.resolve(ann), logOut })
    const button = await screen.findByRole('button', { name: 'Sign out' })
    await user.dblClick(button)
    expect(logOut).toHaveBeenCalledTimes(1)
    await act(async () => {
      finish()
      await Promise.resolve()
    })
    expect(await screen.findByRole('button', { name: 'Create account' })).toBeTruthy()
  })

  it('a failed logOut refreshes the session; still signed in, the message stays', async () => {
    const user = userEvent.setup()
    const getSession = vi.fn(() => Promise.resolve(ann))
    renderPage({ getSession, logOut: () => Promise.reject(new ApiFailure(0, 'offline')) })
    await user.click(await screen.findByRole('button', { name: 'Sign out' }))
    await waitFor(() => {
      expect(getSession).toHaveBeenCalledTimes(2)
    })
    expect(await screen.findByRole('button', { name: 'Sign out' })).toBeTruthy()
    expect(screen.queryByRole('button', { name: 'Create account' })).toBeNull()
  })

  it('a failed logOut whose refetch says anonymous shows the form', async () => {
    const user = userEvent.setup()
    const getSession = vi.fn<() => Promise<Me | undefined>>()
    getSession.mockResolvedValueOnce(ann).mockResolvedValueOnce(undefined)
    renderPage({ getSession, logOut: () => Promise.reject(new ApiFailure(403, 'no', 'forbidden')) })
    await user.click(await screen.findByRole('button', { name: 'Sign out' }))
    expect(await screen.findByRole('button', { name: 'Create account' })).toBeTruthy()
  })

  it('signed in without an invite: no Sign out button', async () => {
    renderPage({ getSession: () => Promise.resolve(ann) }, '')
    await screen.findByText('You are already signed in as Ann.')
    expect(screen.queryByRole('button', { name: 'Sign out' })).toBeNull()
    expect(screen.queryByText(/sign out first/)).toBeNull()
  })
})

describe('the form', () => {
  it('has labelled fields with autocomplete, names, hints, maxLength and a terms link', async () => {
    renderPage({})
    await screen.findByRole('button', { name: 'Create account' })
    expect(email().getAttribute('type')).toBe('email')
    expect(email().getAttribute('autocomplete')).toBe('username')
    expect(email().getAttribute('name')).toBe('email')
    expect(name().getAttribute('autocomplete')).toBe('nickname')
    expect(name().getAttribute('name')).toBe('display_name')
    expect(name().getAttribute('maxlength')).toBe('200')
    expect(password().getAttribute('autocomplete')).toBe('new-password')
    expect(password().getAttribute('type')).toBe('password')
    expect(document.getElementById(password().getAttribute('aria-describedby') ?? '')?.textContent).toBe(
      'At least 12 characters',
    )
    expect(document.getElementById(email().getAttribute('aria-describedby') ?? '')?.textContent).toMatch(/invite/)
    expect(document.getElementById(name().getAttribute('aria-describedby') ?? '')?.textContent).toMatch(/comments/)
    expect(screen.getByRole('checkbox', { name: 'Show password' })).toBeTruthy()
    expect(terms().checked).toBe(false)
    expect(screen.getByRole('checkbox', { name: /CC BY 4\.0/ })).toBeTruthy()
    const link = screen.getByRole('link', { name: 'terms' })
    expect(link.getAttribute('href')).toBe('/terms')
    expect(link.getAttribute('target')).toBe('_blank')
    const rel = (link.getAttribute('rel') ?? '').split(/\s+/)
    expect(rel).toContain('noopener')
    expect(rel).toContain('noreferrer')
    await waitFor(() => {
      expect(document.title).toBe('Sign up · Genome Browser')
    })
  })

  it('an empty submit: every error, focus on Email, nothing sent', async () => {
    const user = userEvent.setup()
    const signUp = vi.fn(() => Promise.resolve(ann))
    renderPage({ signUp })
    await screen.findByRole('button', { name: 'Create account' })
    await submit(user)
    expect(signUp).not.toHaveBeenCalled()
    expect(errorOf(email())?.textContent).toBe('Enter your email.')
    expect(errorOf(name())?.textContent).toBe('Enter a display name.')
    expect(errorOf(password())?.textContent).toBe('Use at least 12 characters.')
    expect(errorOf(terms())?.textContent).toBe('Accept the terms to create an account.')
    for (const input of [email(), name(), password(), terms()]) expect(input.getAttribute('aria-invalid')).toBe('true')
    expect(document.activeElement).toBe(email())
    expect(screen.queryByRole('alert')).toBeNull()
  })

  it.each([
    ['name', { e: 'ann@example.org', n: '', p: 'a long passphrase' }, () => name()],
    ['password', { e: 'ann@example.org', n: 'Ann', p: 'short' }, () => password()],
  ])('focus goes to the first invalid field in form order: %s', async (_l, values, target) => {
    const user = userEvent.setup()
    renderPage({})
    await screen.findByRole('button', { name: 'Create account' })
    await user.type(email(), values.e)
    if (values.n) await user.type(name(), values.n)
    await user.type(password(), values.p)
    await user.click(terms())
    await submit(user)
    expect(document.activeElement).toBe(target())
  })

  it('only the terms missing: focus on the checkbox and the error under it', async () => {
    const user = userEvent.setup()
    const signUp = vi.fn(() => Promise.resolve(ann))
    renderPage({ signUp })
    await screen.findByRole('button', { name: 'Create account' })
    await user.type(email(), 'ann@example.org')
    await user.type(name(), 'Ann')
    await user.type(password(), 'a long passphrase')
    await submit(user)
    expect(document.activeElement).toBe(terms())
    expect(screen.getByText('Accept the terms to create an account.')).toBeTruthy()
    expect(signUp).not.toHaveBeenCalled()
  })

  it('focus returns to the first invalid field on every repeat', async () => {
    const user = userEvent.setup()
    renderPage({})
    const button = await screen.findByRole('button', { name: 'Create account' })
    await submit(user)
    expect(document.activeElement).toBe(email())
    button.focus()
    await submit(user)
    expect(document.activeElement).toBe(email())
  })

  it('a client-rejected email shows the format message', async () => {
    const user = userEvent.setup()
    renderPage({})
    await screen.findByRole('button', { name: 'Create account' })
    await fillAll(user, { e: 'not-an-email' })
    await submit(user)
    expect(errorOf(email())?.textContent).toMatch(/valid email address/)
  })

  it('Show password toggles the type', async () => {
    const user = userEvent.setup()
    renderPage({})
    await user.click(await screen.findByRole('checkbox', { name: 'Show password' }))
    expect(password().getAttribute('type')).toBe('text')
  })
})

describe('submitting', () => {
  it('calls signUp once with the invite, the email, display name, password and acceptTerms; signs in; replaces history', async () => {
    const user = userEvent.setup()
    const signUp = vi.fn(() => Promise.resolve(ann))
    renderPage({ signUp }, `#invite=${TOKEN}`, ['/start'])
    await screen.findByRole('button', { name: 'Create account' })
    await fillAll(user)
    await submit(user)
    await screen.findByText('landed')
    expect(signUp).toHaveBeenCalledTimes(1)
    expect(signUp).toHaveBeenCalledWith({
      inviteToken: TOKEN,
      email: 'ann@example.org',
      displayName: 'Ann',
      password: 'a long passphrase',
      acceptTerms: true,
    })
    expect(screen.getByTestId('session').textContent).toBe('signedIn')
    expect(where()).toBe('/')
    // /signup#invite=... was replaced, not stacked
    await user.click(screen.getByRole('button', { name: 'back' }))
    expect(where()).toBe('/start')
  })

  it('the display name is sent as typed (the server normalises it)', async () => {
    const user = userEvent.setup()
    const signUp = vi.fn(() => Promise.resolve(ann))
    renderPage({ signUp })
    await screen.findByRole('button', { name: 'Create account' })
    await fillAll(user, { n: '  Zoë  ' })
    await submit(user)
    await screen.findByText('landed')
    const call = signUp.mock.calls[0] as unknown as [{ displayName: string }]
    expect(call[0].displayName.trim()).toBe('Zoë')
  })

  it('a double submit makes one call; the button and live region show progress', async () => {
    const user = userEvent.setup()
    let finish!: (me: Me) => void
    const signUp = vi.fn(
      () =>
        new Promise<Me>((resolve) => {
          finish = resolve
        }),
    )
    renderPage({ signUp })
    await screen.findByRole('button', { name: 'Create account' })
    await fillAll(user)
    await user.type(password(), '{Enter}')
    await user.type(password(), '{Enter}')
    const button = await screen.findByRole('button', { name: 'Creating account…' })
    expect((button as HTMLButtonElement).disabled).toBe(true)
    expect(document.querySelector('form')?.getAttribute('aria-busy')).toBe('true')
    expect(document.querySelector('[aria-live="polite"]')?.textContent).toBe('Creating account…')
    expect(signUp).toHaveBeenCalledTimes(1)
    await act(async () => {
      finish(ann)
      await Promise.resolve()
    })
    await screen.findByText('landed')
    expect(signUp).toHaveBeenCalledTimes(1)
  })

  it('a pending success after the page unmounts signs in but does not navigate', async () => {
    const user = userEvent.setup()
    let finish!: (me: Me) => void
    const signUp = vi.fn(
      () =>
        new Promise<Me>((resolve) => {
          finish = resolve
        }),
    )
    renderPage({ signUp }, `#invite=${TOKEN}`, ['/start'])
    await screen.findByRole('button', { name: 'Create account' })
    await fillAll(user)
    await submit(user)
    await waitFor(() => {
      expect(signUp).toHaveBeenCalledTimes(1)
    })
    await user.click(screen.getByRole('button', { name: 'back' }))
    await screen.findByText('landed')
    await act(async () => {
      finish(ann)
      await Promise.resolve()
    })
    expect(screen.getByTestId('session').textContent).toBe('signedIn')
    expect(where()).toBe('/start')
  })
})

describe('failures never show server text', () => {
  const cases: [string, unknown, RegExp | string][] = [
    [
      'network',
      new ApiFailure(0, 'Failed to fetch'),
      'Could not reach the server. Check your connection and try again.',
    ],
    [
      '400',
      new ApiFailure(400, 'invite token revoked for ann', 'invalid_request'),
      /invite link may be invalid, expired or used already/,
    ],
    [
      '409',
      new ApiFailure(409, 'duplicate key ann', 'conflict'),
      'An account with this email address already exists. Try signing in instead.',
    ],
    [
      '429',
      new ApiFailure(429, 'slow', 'rate_limited', { retryAfter: 6 }),
      'Too many attempts. Try again in a little while.',
    ],
    ['403', new ApiFailure(403, 'bad origin', 'forbidden'), 'Something went wrong. Try again.'],
    ['503', new ApiFailure(503, 'db down', 'unavailable'), 'Something went wrong. Try again.'],
    ['non-ApiFailure', new Error('boom'), 'Something went wrong. Try again.'],
  ]
  it.each(cases)('%s', async (_label, error, expected) => {
    const user = userEvent.setup()
    const signUp = vi.fn(() => Promise.reject(error as Error))
    renderPage({ signUp })
    await screen.findByRole('button', { name: 'Create account' })
    await fillAll(user)
    await submit(user)
    const alert = await screen.findByRole('alert')
    if (typeof expected === 'string') expect(alert.textContent).toBe(expected)
    else expect(alert.textContent).toMatch(expected)
    expect(document.body.textContent).not.toMatch(/revoked|duplicate key|bad origin|db down|boom|slow/)
    await waitFor(() => {
      expect(document.activeElement).toBe(alert)
    })
    expect(where()).toBe(`/signup#invite=${TOKEN}`)
    expect(screen.getByTestId('session').textContent).toBe('anonymous')
    // the form keeps what was typed and can be submitted again
    expect(email()).toHaveProperty('value', 'ann@example.org')
    expect(screen.getByRole<HTMLButtonElement>('button', { name: 'Create account' }).disabled).toBe(false)
  })

  it('the same failure twice re-focuses the alert', async () => {
    const user = userEvent.setup()
    const signUp = vi.fn(() => Promise.reject(new ApiFailure(409, 'x', 'conflict')))
    renderPage({ signUp })
    await screen.findByRole('button', { name: 'Create account' })
    await fillAll(user)
    await submit(user)
    const alert = await screen.findByRole('alert')
    await waitFor(() => {
      expect(document.activeElement).toBe(alert)
    })
    email().focus()
    await submit(user)
    await waitFor(() => {
      expect(signUp).toHaveBeenCalledTimes(2)
    })
    await waitFor(() => {
      expect(document.activeElement).toBe(screen.getByRole('alert'))
    })
  })
})
