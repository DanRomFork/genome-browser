// @vitest-environment jsdom
import { screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { describe, expect, it, vi } from 'vitest'
import AccountPage from '../../src/account/AccountPage'
import ChangePasswordForm from '../../src/account/ChangePasswordForm'
import DeleteAccountForm from '../../src/account/DeleteAccountForm'
import { accountFailureMessage } from '../../src/account/messages'
import { useSessionEnded } from '../../src/account/useSessionEnded'
import type { Me } from '../../src/api/accounts'
import { ApiFailure } from '../../src/api/errors'
import { ann, renderAt, visited } from '../support/renderAt'

const NOTICE_ENDED = 'Your session has ended. Sign in again.'
const status = () => document.querySelector('p[role="status"]')
const where = () => screen.getByTestId('where').textContent
const session = () => screen.getByTestId('session').textContent
const errorOf = (input: HTMLElement) =>
  document.getElementById(input.getAttribute('aria-describedby')?.split(' ').at(-1) ?? '')

describe('AccountPage', () => {
  it('shows a loading status while the session is loading', () => {
    renderAt('/account', <AccountPage />, { getSession: () => new Promise(() => undefined) })
    expect(status()?.textContent).toBe('Loading your account…')
    expect(screen.queryByRole('heading', { level: 2, name: 'Account' })).toBeNull()
  })

  it('anonymous: replaced by sign-in with next=/account', async () => {
    renderAt('/account', <AccountPage />, { getSession: () => Promise.resolve(undefined) })
    await screen.findByText('elsewhere')
    expect(where()).toBe('/signin?next=%2Faccount')
  })

  it('a failed session check also goes to sign-in', async () => {
    renderAt('/account', <AccountPage />, { getSession: () => Promise.reject(new ApiFailure(503, 'x')) })
    await screen.findByText('elsewhere')
    expect(where()).toBe('/signin?next=%2Faccount')
  })

  it('signed in: name, email, member since as a long UTC date, and both forms', async () => {
    renderAt('/account', <AccountPage />)
    expect(await screen.findByRole('heading', { level: 2, name: 'Account' })).toBeTruthy()
    const dd = [...document.querySelectorAll('dd')].map((d) => d.textContent)
    // 23:30 UTC on 5 March stays the 5th whatever the local zone is.
    expect(dd).toEqual(['Ann', 'ann@example.org', '5 March 2026'])
    expect(screen.getByRole('heading', { level: 3, name: 'Change password' })).toBeTruthy()
    expect(screen.getByRole('heading', { level: 3, name: 'Delete account' })).toBeTruthy()
    await waitFor(() => {
      expect(document.title).toBe('Account · Genome Browser')
    })
  })

  it('renders names and emails as text, not markup', async () => {
    const me: Me = { ...ann, display_name: '<i>Ann</i>' }
    renderAt('/account', <AccountPage />, { getSession: () => Promise.resolve(me) })
    await screen.findByRole('heading', { level: 2, name: 'Account' })
    expect(document.querySelector('dd i')).toBeNull()
    expect(document.querySelector('dd')?.textContent).toBe('<i>Ann</i>')
  })
})

describe('ChangePasswordForm', () => {
  const current = () => screen.getByLabelText('Current password')
  const next = () => screen.getByLabelText('New password')
  const submit = (user: ReturnType<typeof userEvent.setup>) =>
    user.click(screen.getByRole('button', { name: 'Change password' }))

  async function setup(changePassword: (c: string, n: string) => Promise<void>) {
    const user = userEvent.setup()
    renderAt('/account', <ChangePasswordForm email="ann@example.org" />, { changePassword })
    await screen.findByLabelText('Current password')
    return user
  }
  async function fill(user: ReturnType<typeof userEvent.setup>, c = 'old passphrase', n = 'a new passphrase') {
    if (c) await user.type(current(), c)
    if (n) await user.type(next(), n)
  }

  it('has a hidden username field with the email, and the right autocomplete values', async () => {
    await setup(() => Promise.resolve())
    const username = document.querySelector<HTMLInputElement>('input[name="username"]')
    expect(username?.value).toBe('ann@example.org')
    expect(username?.getAttribute('autocomplete')).toBe('username')
    expect(username?.hidden).toBe(true)
    expect(current().getAttribute('autocomplete')).toBe('current-password')
    expect(next().getAttribute('autocomplete')).toBe('new-password')
    expect(document.getElementById(next().getAttribute('aria-describedby') ?? '')?.textContent).toBe(
      'At least 12 characters',
    )
  })

  it('empty current password: error, focus on it, nothing sent', async () => {
    const changePassword = vi.fn(() => Promise.resolve())
    const user = await setup(changePassword)
    await fill(user, '', 'a new passphrase')
    await submit(user)
    expect(errorOf(current())?.textContent).toBe('Enter your current password.')
    expect(document.activeElement).toBe(current())
    expect(changePassword).not.toHaveBeenCalled()
  })

  it.each([
    ['short', 'short', 'Use at least 12 characters.'],
    ['257 characters', 'a'.repeat(257), 'Use at most 256 characters.'],
  ])('a %s new password: error, focus on it, nothing sent', async (_l, value, message) => {
    const changePassword = vi.fn(() => Promise.resolve())
    const user = await setup(changePassword)
    await user.type(current(), 'old passphrase')
    await user.click(next())
    await user.paste(value)
    await submit(user)
    expect(errorOf(next())?.textContent).toBe(message)
    expect(document.activeElement).toBe(next())
    expect(changePassword).not.toHaveBeenCalled()
  })

  it('both missing: focus goes to the current password first', async () => {
    const user = await setup(() => Promise.resolve())
    await submit(user)
    expect(document.activeElement).toBe(current())
    expect(errorOf(next())?.textContent).toBe('Use at least 12 characters.')
  })

  it('success: sends both passwords, clears the fields, shows the status, stays signed in', async () => {
    const changePassword = vi.fn(() => Promise.resolve())
    const user = await setup(changePassword)
    await fill(user)
    await submit(user)
    await waitFor(() => {
      expect(status()?.textContent).toBe('Your password has been changed. Other devices have been signed out.')
    })
    expect(changePassword).toHaveBeenCalledWith('old passphrase', 'a new passphrase')
    expect(changePassword).toHaveBeenCalledTimes(1)
    expect((current() as HTMLInputElement).value).toBe('')
    expect((next() as HTMLInputElement).value).toBe('')
    expect(session()).toBe('signedIn')
    expect(where()).toBe('/account')
  })

  it('the status disappears on the next submit', async () => {
    const user = await setup(() => Promise.resolve())
    await fill(user)
    await submit(user)
    await waitFor(() => {
      expect(status()?.textContent).not.toBe('')
    })
    await submit(user)
    expect(status()?.textContent).toBe('')
  })

  it('a double submit makes one call', async () => {
    let finish!: () => void
    const changePassword = vi.fn(
      () =>
        new Promise<void>((resolve) => {
          finish = resolve
        }),
    )
    const user = await setup(changePassword)
    await fill(user)
    await user.type(next(), '{Enter}')
    await user.type(next(), '{Enter}')
    expect(changePassword).toHaveBeenCalledTimes(1)
    expect(document.querySelector('form')?.getAttribute('aria-busy')).toBe('true')
    finish()
    await waitFor(() => {
      expect(status()?.textContent).not.toBe('')
    })
  })

  it('403: "Current password is incorrect." on the current field, cleared and focused; new kept', async () => {
    const user = await setup(() => Promise.reject(new ApiFailure(403, 'server says no', 'forbidden')))
    await fill(user)
    await submit(user)
    await waitFor(() => {
      expect(errorOf(current())?.textContent).toBe('Current password is incorrect.')
    })
    expect(current().getAttribute('aria-invalid')).toBe('true')
    expect((current() as HTMLInputElement).value).toBe('')
    expect((next() as HTMLInputElement).value).toBe('a new passphrase')
    expect(document.activeElement).toBe(current())
    expect(screen.queryByRole('alert')).toBeNull()
    expect(document.body.textContent).not.toContain('server says no')
  })

  it('401: the session ends and the user is sent to sign in, then back to /account, with a notice', async () => {
    const user = await setup(() => Promise.reject(new ApiFailure(401, 'x', 'unauthenticated')))
    await fill(user)
    await submit(user)
    await screen.findByText('elsewhere')
    expect(session()).toBe('anonymous')
    expect(where()).toBe('/signin?next=%2Faccount')
    expect(screen.getByTestId('notice').textContent).toBe(NOTICE_ENDED)
  })

  it.each([
    [new ApiFailure(0, 'offline'), 'Could not reach the server. Check your connection and try again.'],
    [new ApiFailure(400, 'weak', 'invalid_request'), 'The new password was not accepted. Choose another one.'],
    [new ApiFailure(429, 'x', 'rate_limited', { retryAfter: 6 }), 'Too many attempts. Try again in 6 seconds.'],
    [new ApiFailure(503, 'db down', 'unavailable'), 'Something went wrong. Try again.'],
    [new Error('boom'), 'Something went wrong. Try again.'],
  ])('other failure %#: a form alert, focused, never server text; fields kept', async (error, message) => {
    const user = await setup(() => Promise.reject(error))
    await fill(user)
    await submit(user)
    const alert = await screen.findByRole('alert')
    expect(alert.textContent).toBe(message)
    await waitFor(() => {
      expect(document.activeElement).toBe(alert)
    })
    expect(document.body.textContent).not.toMatch(/weak|db down|boom/)
    expect(session()).toBe('signedIn')
    expect((next() as HTMLInputElement).value).toBe('a new passphrase')
  })

  it('the same failure twice re-focuses the alert', async () => {
    const changePassword = vi.fn(() => Promise.reject(new ApiFailure(0, 'x')))
    const user = await setup(changePassword)
    await fill(user)
    await submit(user)
    const alert = await screen.findByRole('alert')
    await waitFor(() => {
      expect(document.activeElement).toBe(alert)
    })
    current().focus()
    await submit(user)
    await waitFor(() => {
      expect(changePassword).toHaveBeenCalledTimes(2)
    })
    await waitFor(() => {
      expect(document.activeElement).toBe(screen.getByRole('alert'))
    })
  })
})

describe('DeleteAccountForm', () => {
  const password = () => screen.getByLabelText('Password')
  const del = (user: ReturnType<typeof userEvent.setup>) =>
    user.click(screen.getByRole('button', { name: 'Delete my account' }))

  async function setup(deleteMe: (p: string) => Promise<void>) {
    const user = userEvent.setup()
    renderAt('/account', <DeleteAccountForm />, { deleteMe }, { '/': <p>home</p> })
    await screen.findByLabelText('Password')
    return user
  }

  it('says what happens to comments, that it is irreversible, and has a danger button', async () => {
    await setup(() => Promise.resolve())
    const text = document.body.textContent
    expect(text).toContain('Your comments stay on the site and are shown as written by "deleted user".')
    expect(text).toContain('CC BY 4.0')
    expect(text).toContain('This cannot be undone.')
    const button = screen.getByRole('button', { name: 'Delete my account' })
    expect(button.className).toContain('danger')
    expect(screen.queryByRole('dialog')).toBeNull()
    expect(password().getAttribute('autocomplete')).toBe('current-password')
  })

  it('an empty password: error, focus, nothing sent', async () => {
    const deleteMe = vi.fn(() => Promise.resolve())
    const user = await setup(deleteMe)
    await del(user)
    expect(errorOf(password())?.textContent).toBe('Enter your password to delete your account.')
    expect(document.activeElement).toBe(password())
    expect(deleteMe).not.toHaveBeenCalled()
  })

  it('204 removes the kept comment and reply drafts', async () => {
    sessionStorage.setItem('gb.comment-draft', '{"kept":1}')
    sessionStorage.setItem('gb.reply-draft', '{"kept":2}')
    const user = await setup(() => Promise.resolve())
    await user.type(password(), 'my passphrase')
    await del(user)
    await screen.findByText('home')
    expect(sessionStorage.getItem('gb.comment-draft')).toBeNull()
    expect(sessionStorage.getItem('gb.reply-draft')).toBeNull()
    sessionStorage.clear()
  })

  it('a 401 keeps the drafts (the user signs in again and returns)', async () => {
    sessionStorage.setItem('gb.comment-draft', '{"kept":1}')
    sessionStorage.setItem('gb.reply-draft', '{"kept":2}')
    const user = await setup(() => Promise.reject(new ApiFailure(401, 'x', 'unauthenticated')))
    await user.type(password(), 'my passphrase')
    await del(user)
    await waitFor(() => {
      expect(where()).toContain('/signin')
    })
    expect(sessionStorage.getItem('gb.comment-draft')).not.toBeNull()
    expect(sessionStorage.getItem('gb.reply-draft')).not.toBeNull()
    sessionStorage.clear()
  })

  it('204: lands on / (not /signin) with the notice, and the session is anonymous', async () => {
    const deleteMe = vi.fn(() => Promise.resolve())
    const user = await setup(deleteMe)
    await user.type(password(), 'my passphrase')
    await del(user)
    await screen.findByText('home')
    expect(deleteMe).toHaveBeenCalledWith('my passphrase')
    expect(deleteMe).toHaveBeenCalledTimes(1)
    expect(where()).toBe('/')
    expect(screen.getByTestId('notice').textContent).toBe('Your account has been deleted.')
    await waitFor(() => {
      expect(session()).toBe('anonymous')
    })
  })

  it('a double submit makes one call', async () => {
    let finish!: () => void
    const deleteMe = vi.fn(
      () =>
        new Promise<void>((resolve) => {
          finish = resolve
        }),
    )
    const user = await setup(deleteMe)
    await user.type(password(), 'pw')
    await user.type(password(), '{Enter}')
    await user.type(password(), '{Enter}')
    expect(deleteMe).toHaveBeenCalledTimes(1)
    finish()
    await screen.findByText('home')
  })

  it('403: "Password is incorrect." on the field, cleared and focused, still signed in', async () => {
    const user = await setup(() => Promise.reject(new ApiFailure(403, 'secret detail', 'forbidden')))
    await user.type(password(), 'wrong')
    await del(user)
    await waitFor(() => {
      expect(errorOf(password())?.textContent).toBe('Password is incorrect.')
    })
    expect((password() as HTMLInputElement).value).toBe('')
    expect(document.activeElement).toBe(password())
    expect(session()).toBe('signedIn')
    expect(document.body.textContent).not.toContain('secret detail')
  })

  it('401: session ended, sign-in with next=/account and the notice', async () => {
    const user = await setup(() => Promise.reject(new ApiFailure(401, 'x', 'unauthenticated')))
    await user.type(password(), 'pw')
    await del(user)
    await screen.findByText('elsewhere')
    expect(where()).toBe('/signin?next=%2Faccount')
    expect(screen.getByTestId('notice').textContent).toBe(NOTICE_ENDED)
    expect(session()).toBe('anonymous')
  })

  it.each([
    [new ApiFailure(0, 'offline'), 'Could not reach the server. Check your connection and try again.'],
    [new ApiFailure(429, 'x', 'rate_limited', { retryAfter: 120 }), 'Too many attempts. Try again in 2 minutes.'],
    [new ApiFailure(400, 'bad body', 'invalid_request'), 'Something went wrong. Try again.'],
    [new ApiFailure(500, 'oops', 'internal'), 'Something went wrong. Try again.'],
  ])('failure %#: a focused alert, still signed in, not on /', async (error, message) => {
    const user = await setup(() => Promise.reject(error))
    await user.type(password(), 'pw')
    await del(user)
    const alert = await screen.findByRole('alert')
    expect(alert.textContent).toBe(message)
    await waitFor(() => {
      expect(document.activeElement).toBe(alert)
    })
    expect(where()).toBe('/account')
    expect(session()).toBe('signedIn')
  })
})

describe('deleting from the whole account page', () => {
  it('lands on / with the notice, not on /signin?next=/account (the page must not redirect an account it just deleted)', async () => {
    const user = userEvent.setup()
    const deleteMe = vi.fn(() => Promise.resolve())
    renderAt('/account', <AccountPage />, { deleteMe }, { '/': <p>home</p> })
    const section = (await screen.findByRole('heading', { level: 3, name: 'Delete account' })).closest('section')
    if (!section) throw new Error('no delete section')
    await user.type(within(section).getByLabelText('Password', { exact: true }), 'my passphrase')
    await user.click(within(section).getByRole('button', { name: 'Delete my account' }))
    await waitFor(() => {
      expect(session()).toBe('anonymous')
    })
    await screen.findByText('home')
    expect(where()).toBe('/')
    expect(screen.getByTestId('notice').textContent).toBe('Your account has been deleted.')
  })

  it('never passes through /signin on the way (no intermediate history entry)', async () => {
    const user = userEvent.setup()
    renderAt('/account', <AccountPage />, { deleteMe: () => Promise.resolve() }, { '/': <p>home</p> })
    const section = (await screen.findByRole('heading', { level: 3, name: 'Delete account' })).closest('section')
    if (!section) throw new Error('no delete section')
    await user.type(within(section).getByLabelText('Password', { exact: true }), 'my passphrase')
    await user.click(within(section).getByRole('button', { name: 'Delete my account' }))
    await screen.findByText('home')
    expect(visited).not.toContain('/signin')
    expect(where()).toBe('/')
  })
})

describe('accountFailureMessage retry text', () => {
  const m = (seconds?: number) =>
    accountFailureMessage(
      new ApiFailure(429, 'x', 'rate_limited', seconds === undefined ? undefined : { retryAfter: seconds }),
    )
  it.each([
    [undefined, 'Too many attempts. Try again in a little while.'],
    [0, 'Too many attempts. Try again in a little while.'],
    [1, 'Too many attempts. Try again in 1 second.'],
    [6, 'Too many attempts. Try again in 6 seconds.'],
    [59, 'Too many attempts. Try again in 59 seconds.'],
    [60, 'Too many attempts. Try again in 1 minute.'],
    [61, 'Too many attempts. Try again in 2 minutes.'],
    [120, 'Too many attempts. Try again in 2 minutes.'],
    [121, 'Too many attempts. Try again in 3 minutes.'],
    [900, 'Too many attempts. Try again in 15 minutes.'],
  ])('retryAfter %s', (seconds, want) => {
    expect(m(seconds)).toBe(want)
  })

  it('other statuses', () => {
    expect(accountFailureMessage(new ApiFailure(0, 'x'))).toBe(
      'Could not reach the server. Check your connection and try again.',
    )
    expect(accountFailureMessage(new ApiFailure(400, 'x'))).toBe('Something went wrong. Try again.')
    expect(accountFailureMessage(new ApiFailure(500, 'x'))).toBe('Something went wrong. Try again.')
    expect(accountFailureMessage('text')).toBe('Something went wrong. Try again.')
  })
})

describe('useSessionEnded', () => {
  function Button({ here }: { here: string }) {
    const ended = useSessionEnded()
    return (
      <button
        type="button"
        onClick={() => {
          ended(here)
        }}
      >
        end
      </button>
    )
  }

  it('signs out and navigates (replace) to sign-in for the given page with the notice', async () => {
    const user = userEvent.setup()
    renderAt('/account', <Button here="/account" />)
    await waitFor(() => {
      expect(session()).toBe('signedIn')
    })
    await user.click(screen.getByRole('button', { name: 'end' }))
    await screen.findByText('elsewhere')
    expect(session()).toBe('anonymous')
    expect(where()).toBe('/signin?next=%2Faccount')
    expect(screen.getByTestId('notice').textContent).toBe(NOTICE_ENDED)
  })

  it('a path with a query is encoded into next; the home page gives plain /signin', async () => {
    const user = userEvent.setup()
    const { unmount } = renderAt('/x', <Button here="/t/1?a=b#c" />)
    await user.click(screen.getByRole('button', { name: 'end' }))
    await screen.findByText('elsewhere')
    expect(where()).toBe('/signin?next=%2Ft%2F1%3Fa%3Db%23c')
    unmount()
    renderAt('/x', <Button here="/" />)
    await user.click(screen.getByRole('button', { name: 'end' }))
    await screen.findByText('elsewhere')
    expect(where()).toBe('/signin')
  })
})
