// @vitest-environment jsdom
import { render, waitFor } from '@testing-library/react'
import { MemoryRouter } from 'react-router'
import { describe, expect, it, vi } from 'vitest'
import { ApiProvider, type Api } from '../../src/api/ApiContext'
import { AssemblyView } from '../../src/genome/AssemblyView'
import { fakeAccounts, fakeComments } from '../support/fakeApi'

// Alone in its file so the factory runs only when something requests the module: the counter starts at zero.
const requested = vi.hoisted(() => ({ count: 0 }))
vi.mock('../../src/genome/GenomeView', () => {
  requested.count++
  return { default: () => null }
})

describe('AssemblyView chunk prefetch', () => {
  it('requests the view module on mount, while the config request is still pending', async () => {
    const getJBrowseConfig = vi.fn(() => new Promise<never>(() => undefined))
    const api: Api = {
      comments: fakeComments(),
      catalog: { listAssemblies: () => Promise.resolve([]), getJBrowseConfig },
      accounts: fakeAccounts(),
    }
    expect(requested.count).toBe(0)
    render(
      <ApiProvider api={api}>
        <MemoryRouter>
          <AssemblyView
            assembly={{
              accession: 'GCF_000000001.1',
              name: 'n',
              source: 's',
              organism: { scientific_name: 'x', taxon_id: 1 },
              sequences: [{ name: 'NC_000001.1', length: 10, aliases: [] }],
              annotation_sets: [],
            }}
            initialLocation={{ refName: 'NC_000001.1', start: 0, end: 10 }}
          />
        </MemoryRouter>
      </ApiProvider>,
    )
    expect(getJBrowseConfig).toHaveBeenCalledTimes(1)
    await waitFor(() => {
      expect(requested.count).toBe(1)
    })
  })
})
