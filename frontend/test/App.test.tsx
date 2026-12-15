// @vitest-environment jsdom
import { render, screen } from '@testing-library/react'
import { MemoryRouter } from 'react-router'
import { describe, expect, it, vi } from 'vitest'
import App from '../src/App'
import { SessionProvider } from '../src/account/SessionContext'
import { ApiProvider, type Api } from '../src/api/ApiContext'
import { ApiFailure } from '../src/api/errors'
import { fakeAccounts, fakeComments } from './support/fakeApi'

const fake: Api = {
  comments: fakeComments(),
  accounts: fakeAccounts(),
  catalog: {
    listAssemblies: () => new Promise(() => undefined),
    getJBrowseConfig: () => Promise.reject(new Error('unused')),
  },
}

function renderApp(url: string | { pathname: string; state?: unknown } = '/') {
  return render(
    <ApiProvider api={fake}>
      <SessionProvider>
        <MemoryRouter initialEntries={[url]}>
          <App />
        </MemoryRouter>
      </SessionProvider>
    </ApiProvider>,
  )
}

describe('App notice banner', () => {
  it('shows a notice from location.state above the page', async () => {
    renderApp({ pathname: '/terms', state: { notice: 'Your account has been deleted.' } })
    expect((await screen.findByText('Your account has been deleted.')).getAttribute('role')).toBe('status')
  })

  it('does not show it twice on /signin, which shows its own', async () => {
    renderApp({ pathname: '/signin', state: { notice: 'Your session has ended. Sign in again.' } })
    await screen.findByRole('heading', { level: 2, name: 'Sign in' })
    expect(screen.getAllByText('Your session has ended. Sign in again.')).toHaveLength(1)
  })

  it('shows no banner without a notice', async () => {
    renderApp('/terms')
    await screen.findByRole('heading', { level: 2, name: 'Terms' })
    expect(document.querySelector('.notice')).toBeNull()
  })
})

describe('App', () => {
  it('shows the account menu in the header, and the genome page still renders anonymously', async () => {
    renderApp()
    const banner = screen.getByRole('banner')
    expect(await screen.findByRole('link', { name: 'Sign in' })).toBeTruthy()
    expect(banner.contains(screen.getByRole('navigation', { name: 'Account' }))).toBe(true)
    expect(screen.getByRole('main').textContent).toContain('Loading assemblies')
  })

  it('renders the Genome Browser heading as a link home', () => {
    renderApp()
    const h1 = screen.getByRole('heading', { level: 1, name: 'Genome Browser' })
    expect(h1.querySelector('a')?.getAttribute('href')).toBe('/')
  })

  it('renders a single main landmark and a banner', () => {
    renderApp()
    expect(screen.getAllByRole('main')).toHaveLength(1)
    expect(screen.getAllByRole('banner')).toHaveLength(1)
  })

  it('shows the genome page at /', () => {
    renderApp('/')
    expect(screen.getByRole('status').textContent).toBe('Loading assemblies…')
  })

  it('shows the not-found page for an unknown path', () => {
    renderApp('/nope/never')
    expect(screen.getByRole('heading', { level: 2, name: 'Page not found' })).toBeTruthy()
    expect(screen.getByRole('link', { name: 'Back to the genome view' }).getAttribute('href')).toBe('/')
    expect(document.title).toBe('Not found · Genome Browser')
    expect(screen.queryByRole('status')).toBeNull()
  })

  it('cleans up between tests (setup.ts afterEach(cleanup))', () => {
    renderApp()
    expect(screen.getAllByRole('heading', { level: 1 })).toHaveLength(1)
  })
})

describe('App permalink route', () => {
  const ID = '11111111-1111-4111-8111-111111111111'

  function renderWith(url: string, getThread: Api['comments']['getThread']) {
    const api: Api = { ...fake, comments: fakeComments({ getThread }) }
    return render(
      <ApiProvider api={api}>
        <SessionProvider>
          <MemoryRouter initialEntries={[url]}>
            <App />
          </MemoryRouter>
        </SessionProvider>
      </ApiProvider>,
    )
  }

  it('/t/{id} asks for the thread by id', () => {
    const getThread = vi.fn(() => new Promise<never>(() => undefined))
    renderWith(`/t/${ID}`, getThread)
    expect(screen.getByRole('status').textContent).toBe('Opening the thread…')
    expect(getThread).toHaveBeenCalledWith(ID, expect.any(AbortSignal))
  })

  it('/t/{id} of an unknown thread shows the not-found message inside the app shell', async () => {
    renderWith(`/t/${ID}`, () => Promise.reject(new ApiFailure(404, 'nope')))
    expect(await screen.findByRole('heading', { level: 2, name: 'This thread does not exist.' })).toBeTruthy()
    expect(screen.getByRole('banner')).toBeTruthy()
  })

  it('/t/ without an id is the not-found page', () => {
    renderWith('/t/', () => Promise.reject(new Error('unused')))
    expect(screen.getByRole('heading', { level: 2, name: 'Page not found' })).toBeTruthy()
  })
})
