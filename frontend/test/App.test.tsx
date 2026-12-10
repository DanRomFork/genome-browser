// @vitest-environment jsdom
import { render, screen } from '@testing-library/react'
import { MemoryRouter } from 'react-router'
import { describe, expect, it } from 'vitest'
import App from '../src/App'
import { ApiProvider, type Api } from '../src/api/ApiContext'

const fake: Api = {
  catalog: {
    listAssemblies: () => new Promise(() => undefined),
    getJBrowseConfig: () => Promise.reject(new Error('unused')),
  },
}

function renderApp(url = '/') {
  return render(
    <ApiProvider api={fake}>
      <MemoryRouter initialEntries={[url]}>
        <App />
      </MemoryRouter>
    </ApiProvider>,
  )
}

describe('App', () => {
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
