// @vitest-environment jsdom
import { render, screen } from '@testing-library/react'
import { describe, expect, it, vi } from 'vitest'
import { ApiProvider, useApi, type Api } from '../../src/api/ApiContext'
import { fakeAccounts, fakeComments } from '../support/fakeApi'

function Probe() {
  const api = useApi()
  return <p>{api.catalog === fake.catalog ? 'injected' : 'other'}</p>
}

const fake: Api = {
  comments: fakeComments(),
  accounts: fakeAccounts(),
  catalog: {
    listAssemblies: () => Promise.resolve([]),
    getJBrowseConfig: () => Promise.reject(new Error('unused')),
  },
}

describe('useApi', () => {
  it('throws the documented message outside a provider', () => {
    const spy = vi.spyOn(console, 'error').mockImplementation(() => undefined)
    try {
      expect(() => render(<Probe />)).toThrow('useApi must be used inside an ApiProvider')
    } finally {
      spy.mockRestore()
    }
  })

  it('returns the injected api inside a provider', () => {
    render(
      <ApiProvider api={fake}>
        <Probe />
      </ApiProvider>,
    )
    expect(screen.getByText('injected')).toBeTruthy()
  })
})
