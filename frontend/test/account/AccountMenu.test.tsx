// @vitest-environment jsdom
import { act, render, screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { MemoryRouter, useLocation } from 'react-router'
import { describe, expect, it, vi } from 'vitest'
import AccountMenu from '../../src/account/AccountMenu'
import { SessionProvider } from '../../src/account/SessionContext'
import type { AccountsApi, Me } from '../../src/api/accounts'
import { ApiProvider, type Api } from '../../src/api/ApiContext'
import { ApiFailure } from '../../src/api/errors'
import { fakeAccounts, fakeComments } from '../support/fakeApi'

const ann: Me = { email: 'ann@example.org', display_name: 'Ann', created_at: '2026-12-06T10:00:00Z' }

function renderMenu(accounts: Partial<AccountsApi>, url = '/') {
  const api: Api = {
    comments: fakeComments(),
    accounts: fakeAccounts(accounts),
    catalog: { listAssemblies: () => Promise.resolve([]), getJBrowseConfig: () => Promise.reject(new Error('unused')) },
  }
  return render(
    <ApiProvider api={api}>
      <SessionProvider>
        <MemoryRouter initialEntries={[url]}>
          <AccountMenu />
        </MemoryRouter>
      </SessionProvider>
    </ApiProvider>,
  )
}

describe('AccountMenu', () => {
  it('renders nothing while the session is loading', () => {
    const { container } = renderMenu({ getSession: () => new Promise(() => undefined) })
    expect(container.innerHTML).toBe('')
    expect(screen.queryByRole('navigation')).toBeNull()
  })

  it('anonymous: a Sign in link in a nav labelled Account, next is the current page', async () => {
    renderMenu({}, '/?assembly=GCF_1&loc=NC_1%3A1..50')
    const link = await screen.findByRole('link', { name: 'Sign in' })
    expect(screen.getByRole('navigation', { name: 'Account' })).toBeTruthy()
    expect(link.getAttribute('href')).toBe('/signin?next=%2F%3Fassembly%3DGCF_1%26loc%3DNC_1%253A1..50')
    expect(screen.queryByRole('button')).toBeNull()
  })

  it('anonymous on the home page links to plain /signin', async () => {
    renderMenu({})
    expect((await screen.findByRole('link', { name: 'Sign in' })).getAttribute('href')).toBe('/signin')
  })

  it('a failed session check looks like anonymous', async () => {
    renderMenu({ getSession: () => Promise.reject(new ApiFailure(503, 'down', 'unavailable')) })
    expect(await screen.findByRole('link', { name: 'Sign in' })).toBeTruthy()
  })

  it('signed in: the display name and a Sign out button, no Sign in link', async () => {
    renderMenu({ getSession: () => Promise.resolve(ann) })
    expect(await screen.findByRole('button', { name: 'Sign out' })).toBeTruthy()
    expect(screen.getByRole('navigation', { name: 'Account' }).textContent).toContain('Ann')
    expect(screen.queryByRole('link', { name: 'Sign in' })).toBeNull()
  })

  it('shows the name as text, not markup', async () => {
    renderMenu({ getSession: () => Promise.resolve({ ...ann, display_name: '<b>Ann</b>' }) })
    await screen.findByRole('button', { name: 'Sign out' })
    expect(screen.getByRole('navigation').textContent).toContain('<b>Ann</b>')
    expect(document.querySelector('nav b')).toBeNull()
  })

  it('Sign out calls logOut once and then shows the anonymous menu', async () => {
    const user = userEvent.setup()
    const logOut = vi.fn(() => Promise.resolve())
    renderMenu({ getSession: () => Promise.resolve(ann), logOut })
    await user.click(await screen.findByRole('button', { name: 'Sign out' }))
    expect(await screen.findByRole('link', { name: 'Sign in' })).toBeTruthy()
    expect(logOut).toHaveBeenCalledTimes(1)
    expect(screen.queryByRole('button', { name: 'Sign out' })).toBeNull()
  })

  it('Sign out removes the kept comment and reply drafts; a failed sign-out keeps them', async () => {
    const user = userEvent.setup()
    sessionStorage.setItem('gb.comment-draft', '{"kept":1}')
    sessionStorage.setItem('gb.reply-draft', '{"kept":2}')
    const logOut = vi.fn<AccountsApi['logOut']>().mockRejectedValueOnce(new ApiFailure(0, 'down')).mockResolvedValue()
    renderMenu({ getSession: () => Promise.resolve(ann), logOut })
    await user.click(await screen.findByRole('button', { name: 'Sign out' }))
    await waitFor(() => {
      expect(logOut).toHaveBeenCalledTimes(1)
    })
    expect(sessionStorage.getItem('gb.comment-draft')).not.toBeNull()
    expect(sessionStorage.getItem('gb.reply-draft')).not.toBeNull()
    await user.click(await screen.findByRole('button', { name: 'Sign out' }))
    await screen.findByRole('link', { name: 'Sign in' })
    expect(sessionStorage.getItem('gb.comment-draft')).toBeNull()
    expect(sessionStorage.getItem('gb.reply-draft')).toBeNull()
    sessionStorage.clear()
  })

  it('a double click calls logOut once while it is in flight', async () => {
    const user = userEvent.setup()
    let finish!: () => void
    const logOut = vi.fn(
      () =>
        new Promise<void>((resolve) => {
          finish = resolve
        }),
    )
    renderMenu({ getSession: () => Promise.resolve(ann), logOut })
    const button = await screen.findByRole('button', { name: 'Sign out' })
    await user.dblClick(button)
    await user.click(button)
    expect(logOut).toHaveBeenCalledTimes(1)
    await act(async () => {
      finish()
      await Promise.resolve()
    })
    expect(await screen.findByRole('link', { name: 'Sign in' })).toBeTruthy()
    expect(logOut).toHaveBeenCalledTimes(1)
  })

  it('a failed logOut refreshes the session and the menu follows the refetch (still signed in)', async () => {
    const user = userEvent.setup()
    const getSession = vi.fn(() => Promise.resolve(ann))
    const logOut = vi.fn(() => Promise.reject(new ApiFailure(0, 'Failed to fetch')))
    renderMenu({ getSession, logOut })
    await user.click(await screen.findByRole('button', { name: 'Sign out' }))
    await waitFor(() => {
      expect(getSession).toHaveBeenCalledTimes(2)
    })
    expect(await screen.findByRole('button', { name: 'Sign out' })).toBeTruthy()
  })

  it('a failed logOut whose refetch says anonymous shows Sign in', async () => {
    const user = userEvent.setup()
    const getSession = vi.fn<() => Promise<Me | undefined>>()
    getSession.mockResolvedValueOnce(ann).mockResolvedValueOnce(undefined)
    renderMenu({ getSession, logOut: () => Promise.reject(new ApiFailure(403, 'no', 'forbidden')) })
    await user.click(await screen.findByRole('button', { name: 'Sign out' }))
    expect(await screen.findByRole('link', { name: 'Sign in' })).toBeTruthy()
  })

  it('logOut and the refetch both failing keeps the name and a clickable Sign out button', async () => {
    const user = userEvent.setup()
    const getSession = vi.fn<() => Promise<Me | undefined>>()
    getSession.mockResolvedValueOnce(ann).mockRejectedValue(new ApiFailure(0, 'Failed to fetch'))
    const logOut = vi
      .fn<() => Promise<void>>()
      .mockRejectedValueOnce(new ApiFailure(0, 'Failed to fetch'))
      .mockResolvedValueOnce(undefined)
    renderMenu({ getSession, logOut })
    await user.click(await screen.findByRole('button', { name: 'Sign out' }))
    await waitFor(() => {
      expect(getSession).toHaveBeenCalledTimes(2)
    })
    await act(async () => {
      await Promise.resolve()
    })
    expect(screen.getByRole('navigation', { name: 'Account' }).textContent).toContain('Ann')
    expect(screen.queryByRole('link', { name: 'Sign in' })).toBeNull()
    await user.click(screen.getByRole('button', { name: 'Sign out' }))
    expect(await screen.findByRole('link', { name: 'Sign in' })).toBeTruthy()
    expect(logOut).toHaveBeenCalledTimes(2)
  })

  it('after a failed logOut the button works again', async () => {
    const user = userEvent.setup()
    const logOut = vi
      .fn<() => Promise<void>>()
      .mockRejectedValueOnce(new ApiFailure(0, 'Failed to fetch'))
      .mockResolvedValueOnce(undefined)
    renderMenu({ getSession: () => Promise.resolve(ann), logOut })
    await user.click(await screen.findByRole('button', { name: 'Sign out' }))
    await waitFor(() => {
      expect(logOut).toHaveBeenCalledTimes(1)
    })
    await user.click(await screen.findByRole('button', { name: 'Sign out' }))
    expect(await screen.findByRole('link', { name: 'Sign in' })).toBeTruthy()
    expect(logOut).toHaveBeenCalledTimes(2)
  })

  it('is operable from the keyboard', async () => {
    const user = userEvent.setup()
    const logOut = vi.fn(() => Promise.resolve())
    renderMenu({ getSession: () => Promise.resolve(ann), logOut })
    const button = await screen.findByRole('button', { name: 'Sign out' })
    await user.tab()
    expect(document.activeElement).toBe(screen.getByRole('link', { name: 'Account' }))
    await user.tab()
    expect(document.activeElement).toBe(button)
    await user.keyboard('{Enter}')
    expect(await screen.findByRole('link', { name: 'Sign in' })).toBeTruthy()
    expect(logOut).toHaveBeenCalledTimes(1)
  })

  it('the Sign in link can be focused with Tab', async () => {
    const user = userEvent.setup()
    renderMenu({})
    const link = await screen.findByRole('link', { name: 'Sign in' })
    await user.tab()
    expect(document.activeElement).toBe(link)
  })

  it('signed in: an Account link to /account next to the name', async () => {
    renderMenu({ getSession: () => Promise.resolve(ann) })
    const link = await screen.findByRole('link', { name: 'Account' })
    expect(link.getAttribute('href')).toBe('/account')
    expect(screen.getByRole('navigation', { name: 'Account' }).textContent).toContain('Ann')
  })

  it('anonymous: no Account link', async () => {
    renderMenu({})
    await screen.findByRole('link', { name: 'Sign in' })
    expect(screen.queryByRole('link', { name: 'Account' })).toBeNull()
  })

  it('signing out while on /account goes to /, elsewhere stays', async () => {
    const user = userEvent.setup()
    const api: Api = {
      comments: fakeComments(),
      accounts: fakeAccounts({ getSession: () => Promise.resolve(ann), logOut: () => Promise.resolve() }),
      catalog: {
        listAssemblies: () => Promise.resolve([]),
        getJBrowseConfig: () => Promise.reject(new Error('unused')),
      },
    }
    function Where() {
      const l = useLocation()
      return <output data-testid="where">{l.pathname}</output>
    }
    render(
      <ApiProvider api={api}>
        <SessionProvider>
          <MemoryRouter initialEntries={['/account']}>
            <Where />
            <AccountMenu />
          </MemoryRouter>
        </SessionProvider>
      </ApiProvider>,
    )
    await user.click(await screen.findByRole('button', { name: 'Sign out' }))
    expect(await screen.findByRole('link', { name: 'Sign in' })).toBeTruthy()
    expect(screen.getByTestId('where').textContent).toBe('/')
  })

  it('signing out on another page stays on it', async () => {
    const user = userEvent.setup()
    const api: Api = {
      comments: fakeComments(),
      accounts: fakeAccounts({ getSession: () => Promise.resolve(ann), logOut: () => Promise.resolve() }),
      catalog: {
        listAssemblies: () => Promise.resolve([]),
        getJBrowseConfig: () => Promise.reject(new Error('unused')),
      },
    }
    function Where() {
      const l = useLocation()
      return <output data-testid="where">{l.pathname}</output>
    }
    render(
      <ApiProvider api={api}>
        <SessionProvider>
          <MemoryRouter initialEntries={['/terms']}>
            <Where />
            <AccountMenu />
          </MemoryRouter>
        </SessionProvider>
      </ApiProvider>,
    )
    await user.click(await screen.findByRole('button', { name: 'Sign out' }))
    await screen.findByRole('link', { name: 'Sign in' })
    expect(screen.getByTestId('where').textContent).toBe('/terms')
  })
})
