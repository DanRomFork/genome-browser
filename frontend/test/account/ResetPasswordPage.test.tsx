// @vitest-environment jsdom
import { act, render, screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { MemoryRouter, Route, Routes, useLocation, useNavigate } from 'react-router'
import { describe, expect, it, vi } from 'vitest'
import ResetPasswordPage from '../../src/account/ResetPasswordPage'
import { resetFailureMessage } from '../../src/account/messages'
import { SessionProvider, useSession } from '../../src/account/SessionContext'
import type { AccountsApi, Me } from '../../src/api/accounts'
import { ApiProvider, type Api } from '../../src/api/ApiContext'
import { ApiFailure } from '../../src/api/errors'
import { fakeAccounts, fakeComments } from '../support/fakeApi'

const TOKEN = 'A1b2C3d4E5f6G7h8I9j0K1l2M3n4O5p6Q7r8S9t0U-_'
const ann: Me = { email: 'ann@example.org', display_name: 'Ann', created_at: '2026-12-06T10:00:00Z' }
const NOTICE = 'Your password has been changed. Sign in with your new password.'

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
function SignInStub() {
  const { state } = useLocation() as { state: { notice?: string } | null }
  return <p data-testid="signin">{state?.notice ?? 'no notice'}</p>
}

function renderPage(accounts: Partial<AccountsApi>, hash = `#token=${TOKEN}`, history: string[] = []) {
  const api: Api = {
    comments: fakeComments(),
    accounts: fakeAccounts(accounts),
    catalog: { listAssemblies: () => Promise.resolve([]), getJBrowseConfig: () => Promise.reject(new Error('unused')) },
  }
  return render(
    <ApiProvider api={api}>
      <SessionProvider>
        <MemoryRouter initialEntries={[...history, `/reset-password${hash}`]} initialIndex={history.length}>
          <Where />
          <SessionState />
          <Routes>
            <Route path="/reset-password" element={<ResetPasswordPage />} />
            <Route path="/signin" element={<SignInStub />} />
            <Route path="*" element={<p>landed</p>} />
          </Routes>
        </MemoryRouter>
      </SessionProvider>
    </ApiProvider>,
  )
}

const where = () => screen.getByTestId('where').textContent
const password = () => screen.getByLabelText('New password')
const submit = (user: ReturnType<typeof userEvent.setup>) =>
  user.click(screen.getByRole('button', { name: 'Set new password' }))
const errorOf = (input: HTMLElement) =>
  document.getElementById(input.getAttribute('aria-describedby')?.split(' ').at(-1) ?? '')

describe('reset token from the fragment', () => {
  it('a well-formed token shows the form', async () => {
    renderPage({})
    expect(await screen.findByRole('button', { name: 'Set new password' })).toBeTruthy()
  })

  it.each([
    ['no fragment', ''],
    ['empty fragment', '#'],
    ['an invite key, not token', `#invite=${TOKEN}`],
    ['empty value', '#token='],
    ['too short', `#token=${TOKEN.slice(1)}`],
    ['too long', `#token=${TOKEN}A`],
    ['bad character', `#token=${TOKEN.slice(0, 42)}!`],
    ['padding', `#token=${TOKEN.slice(0, 42)}=`],
    ['plus', `#token=${TOKEN.slice(0, 42)}+`],
    ['slash', `#token=${TOKEN.slice(0, 42)}/`],
    ['the token as the key', `#${TOKEN}`],
  ])('%s: the no-link state, no form', async (_label, hash) => {
    renderPage({}, hash)
    expect(await screen.findByText(/This page needs a reset link from an administrator/)).toBeTruthy()
    expect(screen.queryByRole('button', { name: 'Set new password' })).toBeNull()
    expect(screen.queryByLabelText('New password')).toBeNull()
    expect(screen.getByRole('link', { name: 'Sign in' }).getAttribute('href')).toBe('/signin')
  })

  it('other fragment parameters do not matter, and an encoded valid token is accepted', async () => {
    renderPage({}, `#x=1&token=${encodeURIComponent(TOKEN)}&y=2`)
    expect(await screen.findByRole('button', { name: 'Set new password' })).toBeTruthy()
  })
})

describe('the form', () => {
  it('has a labelled new-password field with autocomplete, hint, Show password and a title', async () => {
    const user = userEvent.setup()
    renderPage({})
    await screen.findByRole('button', { name: 'Set new password' })
    expect(password().getAttribute('autocomplete')).toBe('new-password')
    expect(password().getAttribute('type')).toBe('password')
    expect(document.getElementById(password().getAttribute('aria-describedby') ?? '')?.textContent).toBe(
      'At least 12 characters',
    )
    await user.click(screen.getByRole('checkbox', { name: 'Show password' }))
    expect(password().getAttribute('type')).toBe('text')
    await waitFor(() => {
      expect(document.title).toBe('Reset password · Genome Browser')
    })
    expect(document.querySelector('form')?.outerHTML).not.toContain(TOKEN)
  })

  it.each([
    ['empty', '', 'Use at least 12 characters.'],
    ['11 characters', 'a'.repeat(11), 'Use at least 12 characters.'],
    ['257 characters', 'a'.repeat(257), 'Use at most 256 characters.'],
    ['257 emoji', '\u{1F600}'.repeat(257), 'Use at most 256 characters.'],
    ['5 ligatures (10 after NFKC)', 'ﬁ'.repeat(5), 'Use at least 12 characters.'],
    ['129 ligatures (258 after NFKC)', 'ﬁ'.repeat(129), 'Use at most 256 characters.'],
  ])('%s: error, focus, nothing sent', async (_label, value, message) => {
    const user = userEvent.setup()
    const resetPassword = vi.fn(() => Promise.resolve())
    renderPage({ resetPassword })
    await screen.findByRole('button', { name: 'Set new password' })
    if (value !== '') await user.click(password()).then(() => user.paste(value))
    await submit(user)
    expect(resetPassword).not.toHaveBeenCalled()
    expect(errorOf(password())?.textContent).toBe(message)
    expect(password().getAttribute('aria-invalid')).toBe('true')
    expect(document.activeElement).toBe(password())
    expect(screen.queryByRole('alert')).toBeNull()
  })

  it('accepts 12 characters, 6 ligatures (12 after NFKC) and 256 characters', async () => {
    for (const value of ['a'.repeat(12), 'ﬁ'.repeat(6), 'a'.repeat(256)]) {
      const user = userEvent.setup()
      const resetPassword = vi.fn(() => Promise.resolve())
      const { unmount } = renderPage({ resetPassword })
      await screen.findByRole('button', { name: 'Set new password' })
      await user.click(password())
      await user.paste(value)
      await submit(user)
      await waitFor(() => {
        expect(resetPassword).toHaveBeenCalledTimes(1)
      })
      unmount()
    }
  })

  it('every invalid submit puts focus back on the field', async () => {
    const user = userEvent.setup()
    renderPage({})
    const button = await screen.findByRole('button', { name: 'Set new password' })
    await submit(user)
    expect(document.activeElement).toBe(password())
    button.focus()
    await submit(user)
    expect(document.activeElement).toBe(password())
  })
})

describe('success', () => {
  it('removes the kept comment and reply drafts', async () => {
    const user = userEvent.setup()
    sessionStorage.setItem('gb.comment-draft', '{"kept":1}')
    sessionStorage.setItem('gb.reply-draft', '{"kept":2}')
    renderPage({ resetPassword: () => Promise.resolve() }, `#token=${TOKEN}`, ['/start'])
    await screen.findByRole('button', { name: 'Set new password' })
    await user.click(password())
    await user.paste('a new passphrase')
    await submit(user)
    await screen.findByTestId('signin')
    expect(sessionStorage.getItem('gb.comment-draft')).toBeNull()
    expect(sessionStorage.getItem('gb.reply-draft')).toBeNull()
    sessionStorage.clear()
  })

  it('sends the token and the raw password once, signs out, re-checks, and shows the notice on /signin', async () => {
    const user = userEvent.setup()
    const resetPassword = vi.fn(() => Promise.resolve())
    const getSession = vi.fn(() => Promise.resolve<Me | undefined>(undefined))
    renderPage({ resetPassword, getSession }, `#token=${TOKEN}`, ['/start'])
    await screen.findByRole('button', { name: 'Set new password' })
    await user.click(password())
    await user.paste('  a new passphrase  ')
    await submit(user)
    expect((await screen.findByTestId('signin')).textContent).toBe(NOTICE)
    expect(resetPassword).toHaveBeenCalledTimes(1)
    expect(resetPassword).toHaveBeenCalledWith(TOKEN, '  a new passphrase  ')
    expect(getSession).toHaveBeenCalledTimes(2)
    await waitFor(() => {
      expect(screen.getByTestId('session').textContent).toBe('anonymous')
    })
    expect(where()).toBe('/signin')
    await user.click(screen.getByRole('button', { name: 'back' }))
    expect(where()).toBe('/start')
  })

  it('signed in as the account being reset: the re-check says anonymous', async () => {
    const user = userEvent.setup()
    const getSession = vi.fn<() => Promise<Me | undefined>>()
    getSession.mockResolvedValueOnce(ann).mockResolvedValue(undefined)
    renderPage({ getSession, resetPassword: () => Promise.resolve() })
    await screen.findByRole('button', { name: 'Set new password' })
    await user.type(password(), 'a new passphrase')
    await submit(user)
    await screen.findByTestId('signin')
    await waitFor(() => {
      expect(screen.getByTestId('session').textContent).toBe('anonymous')
    })
  })

  it('signed in as a different account: the re-check keeps that user signed in', async () => {
    const user = userEvent.setup()
    const getSession = vi.fn(() => Promise.resolve<Me | undefined>(ann))
    renderPage({ getSession, resetPassword: () => Promise.resolve() })
    await waitFor(() => {
      expect(screen.getByTestId('session').textContent).toBe('signedIn')
    })
    await user.type(password(), 'a new passphrase')
    await submit(user)
    await screen.findByTestId('signin')
    await waitFor(() => {
      expect(getSession).toHaveBeenCalledTimes(2)
    })
    await waitFor(() => {
      expect(screen.getByTestId('session').textContent).toBe('signedIn')
    })
  })

  it('a double submit makes one call; button, aria-busy and live region show progress', async () => {
    const user = userEvent.setup()
    let finish!: () => void
    const resetPassword = vi.fn(
      () =>
        new Promise<void>((resolve) => {
          finish = resolve
        }),
    )
    renderPage({ resetPassword })
    await screen.findByRole('button', { name: 'Set new password' })
    await user.type(password(), 'a new passphrase')
    await user.type(password(), '{Enter}')
    await user.type(password(), '{Enter}')
    const button = await screen.findByRole('button', { name: 'Saving…' })
    expect((button as HTMLButtonElement).disabled).toBe(true)
    expect(document.querySelector('form')?.getAttribute('aria-busy')).toBe('true')
    expect(document.querySelector('[aria-live="polite"]')?.textContent).toBe('Saving…')
    expect(resetPassword).toHaveBeenCalledTimes(1)
    await act(async () => {
      finish()
      await Promise.resolve()
    })
    await screen.findByTestId('signin')
    expect(resetPassword).toHaveBeenCalledTimes(1)
  })

  it('after the page unmounts, a pending success still signs out and re-checks but does not navigate', async () => {
    const user = userEvent.setup()
    let finish!: () => void
    const resetPassword = vi.fn(
      () =>
        new Promise<void>((resolve) => {
          finish = resolve
        }),
    )
    const getSession = vi.fn(() => Promise.resolve<Me | undefined>(undefined))
    renderPage({ resetPassword, getSession }, `#token=${TOKEN}`, ['/start'])
    await screen.findByRole('button', { name: 'Set new password' })
    await user.type(password(), 'a new passphrase')
    await submit(user)
    await waitFor(() => {
      expect(resetPassword).toHaveBeenCalledTimes(1)
    })
    await user.click(screen.getByRole('button', { name: 'back' }))
    await screen.findByText('landed')
    await act(async () => {
      finish()
      await Promise.resolve()
    })
    expect(getSession).toHaveBeenCalledTimes(2)
    expect(screen.getByTestId('session').textContent).toBe('anonymous')
    expect(where()).toBe('/start')
  })
})

describe('failures never show server text', () => {
  const cases: [string, unknown, string][] = [
    [
      'network',
      new ApiFailure(0, 'Failed to fetch'),
      'Could not reach the server. Check your connection and try again.',
    ],
    [
      '400',
      new ApiFailure(400, 'token expired for ann', 'invalid_request'),
      'This reset link is invalid, has expired or was used already. Ask an administrator for a new link.',
    ],
    ['429', new ApiFailure(429, 'slow down', 'rate_limited'), 'Too many attempts. Try again in a little while.'],
    ['403', new ApiFailure(403, 'bad origin', 'forbidden'), 'Something went wrong. Try again.'],
    ['503', new ApiFailure(503, 'db down', 'unavailable'), 'Something went wrong. Try again.'],
    ['non-ApiFailure', new Error('boom'), 'Something went wrong. Try again.'],
  ]
  it.each(cases)('%s', async (_label, error, expected) => {
    const user = userEvent.setup()
    const getSession = vi.fn(() => Promise.resolve<Me | undefined>(undefined))
    const resetPassword = vi.fn(() => Promise.reject(error as Error))
    renderPage({ resetPassword, getSession })
    await screen.findByRole('button', { name: 'Set new password' })
    await user.type(password(), 'a new passphrase')
    await submit(user)
    const alert = await screen.findByRole('alert')
    expect(alert.textContent).toBe(expected)
    expect(document.body.textContent).not.toMatch(/token expired|slow down|bad origin|db down|boom/)
    await waitFor(() => {
      expect(document.activeElement).toBe(alert)
    })
    expect(where()).toBe(`/reset-password#token=${TOKEN}`)
    expect(screen.getByRole<HTMLButtonElement>('button', { name: 'Set new password' }).disabled).toBe(false)
    expect(getSession).toHaveBeenCalledTimes(1)
  })

  it('the same failure twice re-focuses the alert, and the form can be submitted again', async () => {
    const user = userEvent.setup()
    const resetPassword = vi.fn(() => Promise.reject(new ApiFailure(400, 'x', 'invalid_request')))
    renderPage({ resetPassword })
    await screen.findByRole('button', { name: 'Set new password' })
    await user.type(password(), 'a new passphrase')
    await submit(user)
    const alert = await screen.findByRole('alert')
    await waitFor(() => {
      expect(document.activeElement).toBe(alert)
    })
    password().focus()
    await submit(user)
    await waitFor(() => {
      expect(resetPassword).toHaveBeenCalledTimes(2)
    })
    await waitFor(() => {
      expect(document.activeElement).toBe(screen.getByRole('alert'))
    })
  })
})

describe('resetFailureMessage', () => {
  it.each([
    [new ApiFailure(0, 'x'), 'Could not reach the server. Check your connection and try again.'],
    [new ApiFailure(400, 'x', 'invalid_request'), /reset link is invalid, has expired or was used already/],
    [new ApiFailure(429, 'x', 'rate_limited', { retryAfter: 6 }), 'Too many attempts. Try again in a little while.'],
    [new ApiFailure(401, 'x'), 'Something went wrong. Try again.'],
    [new ApiFailure(500, 'x'), 'Something went wrong. Try again.'],
    [new Error('x'), 'Something went wrong. Try again.'],
    ['text', 'Something went wrong. Try again.'],
    [undefined, 'Something went wrong. Try again.'],
  ] as const)('%#', (error, want) => {
    const message = resetFailureMessage(error)
    if (typeof want === 'string') expect(message).toBe(want)
    else expect(message).toMatch(want)
  })
})
