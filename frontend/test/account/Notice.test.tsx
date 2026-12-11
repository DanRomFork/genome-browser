// @vitest-environment jsdom
import { render, screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { MemoryRouter, Route, Routes, useLocation, useNavigate, useSearchParams } from 'react-router'
import { describe, expect, it } from 'vitest'
import Notice from '../../src/account/Notice'
import { noticeFrom } from '../../src/account/noticeFrom'

const renderWith = (state: unknown) =>
  render(
    <MemoryRouter initialEntries={[{ pathname: '/', state }]}>
      <Notice />
    </MemoryRouter>,
  )

describe('Notice', () => {
  it('shows a string notice from location.state as a status', () => {
    renderWith({ notice: 'Your account has been deleted.' })
    expect(screen.getByRole('status').textContent).toBe('Your account has been deleted.')
  })

  it('renders it as text, not markup', () => {
    renderWith({ notice: '<b>hi</b>' })
    expect(screen.getByRole('status').textContent).toBe('<b>hi</b>')
    expect(document.querySelector('b')).toBeNull()
  })

  it.each([undefined, null, 'text', 5, {}, { notice: 5 }, { notice: { a: 1 } }, { notice: null }, { notice: ['x'] }])(
    'renders nothing for state %j',
    (state) => {
      const { container } = renderWith(state)
      expect(container.innerHTML).toBe('')
    },
  )
})

describe('noticeFrom', () => {
  it('returns only a string notice', () => {
    expect(noticeFrom({ notice: 'a' })).toBe('a')
    expect(noticeFrom({ notice: '' })).toBe('')
    expect(noticeFrom({ notice: 1 })).toBeUndefined()
    expect(noticeFrom(null)).toBeUndefined()
  })
})

function Probe() {
  const location = useLocation()
  const navigate = useNavigate()
  const [, setParams] = useSearchParams()
  return (
    <>
      <output data-testid="where">{location.pathname + location.search}</output>
      <output data-testid="state">{JSON.stringify(location.state)}</output>
      <button
        type="button"
        onClick={() => {
          setParams({ a: '1' }, { replace: true })
        }}
      >
        same path
      </button>
      <button
        type="button"
        onClick={() => {
          void navigate('/other')
        }}
      >
        other path
      </button>
      <button
        type="button"
        onClick={() => {
          void navigate('/', { state: { notice: 'Second notice.' } })
        }}
      >
        second notice
      </button>
      <button
        type="button"
        onClick={() => {
          void navigate('/signin', { state: { notice: 'For the sign-in page.' } })
        }}
      >
        to signin
      </button>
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

function renderApp(initial: unknown, path = '/') {
  return render(
    <MemoryRouter initialEntries={['/before', { pathname: path, state: initial }]} initialIndex={1}>
      <Probe />
      <Notice />
      <Routes>
        <Route path="*" element={<p>page</p>} />
      </Routes>
    </MemoryRouter>,
  )
}

const banner = () => screen.queryByText(/./, { selector: 'p.notice' })
const state = () => screen.getByTestId('state').textContent

describe('Notice is one-off', () => {
  it('stays on screen but is taken out of the history entry', async () => {
    renderApp({ notice: 'Your account has been deleted.' })
    expect(banner()?.textContent).toBe('Your account has been deleted.')
    await waitFor(() => {
      expect(state()).toBe('null')
    })
    expect(banner()?.textContent).toBe('Your account has been deleted.')
    expect(screen.getByTestId('where').textContent).toBe('/')
  })

  it('replaces the entry: Back goes to the page before, not to a copy of this one', async () => {
    const user = userEvent.setup()
    renderApp({ notice: 'Gone soon.' })
    await waitFor(() => {
      expect(state()).toBe('null')
    })
    await user.click(screen.getByRole('button', { name: 'back' }))
    expect(screen.getByTestId('where').textContent).toBe('/before')
    expect(banner()).toBeNull()
  })

  it('survives a same-path URL replace', async () => {
    const user = userEvent.setup()
    renderApp({ notice: 'Still here.' })
    await waitFor(() => {
      expect(state()).toBe('null')
    })
    await user.click(screen.getByRole('button', { name: 'same path' }))
    expect(screen.getByTestId('where').textContent).toBe('/?a=1')
    expect(banner()?.textContent).toBe('Still here.')
  })

  it('disappears when navigating to another path, and does not come back on returning', async () => {
    const user = userEvent.setup()
    renderApp({ notice: 'Only here.' })
    await waitFor(() => {
      expect(state()).toBe('null')
    })
    await user.click(screen.getByRole('button', { name: 'other path' }))
    expect(banner()).toBeNull()
    await user.click(screen.getByRole('button', { name: 'back' }))
    expect(screen.getByTestId('where').textContent).toBe('/')
    expect(banner()).toBeNull()
  })

  it('a second, different notice replaces the first', async () => {
    const user = userEvent.setup()
    renderApp({ notice: 'First notice.' })
    await waitFor(() => {
      expect(state()).toBe('null')
    })
    await user.click(screen.getByRole('button', { name: 'second notice' }))
    await waitFor(() => {
      expect(banner()?.textContent).toBe('Second notice.')
    })
    expect(screen.queryByText('First notice.')).toBeNull()
    await waitFor(() => {
      expect(state()).toBe('null')
    })
  })

  it('a notice for /signin is left in place for the sign-in page', async () => {
    const user = userEvent.setup()
    renderApp(undefined)
    await user.click(screen.getByRole('button', { name: 'to signin' }))
    expect(screen.getByTestId('where').textContent).toBe('/signin')
    expect(banner()).toBeNull()
    await waitFor(() => {
      expect(state()).toBe('{"notice":"For the sign-in page."}')
    })
  })

  it('no notice: no navigation happens', () => {
    renderApp(undefined)
    expect(banner()).toBeNull()
    expect(state()).toBe('null')
  })
})
