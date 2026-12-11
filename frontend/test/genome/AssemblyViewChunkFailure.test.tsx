// @vitest-environment jsdom
import { render, screen } from '@testing-library/react'
import { MemoryRouter } from 'react-router'
import { afterEach, beforeEach, describe, expect, it, vi, type MockInstance } from 'vitest'
import { ApiProvider, type Api } from '../../src/api/ApiContext'
import { AssemblyView } from '../../src/genome/AssemblyView'
import { fakeAccounts, fakeComments } from '../support/fakeApi'

// The chunk cannot be loaded (a stale tab after a rebuild).
vi.mock('../../src/genome/GenomeView', () => {
  throw new Error('Failed to fetch dynamically imported module')
})

let errorSpy: MockInstance
beforeEach(() => {
  errorSpy = vi.spyOn(console, 'error').mockImplementation(() => undefined)
})
afterEach(() => {
  errorSpy.mockRestore()
})

describe('AssemblyView when the view chunk fails to load', () => {
  it('shows the boundary alert with a Reload button, not a crash', async () => {
    const api: Api = {
      comments: fakeComments(),
      accounts: fakeAccounts(),
      catalog: {
        listAssemblies: () => Promise.resolve([]),
        getJBrowseConfig: () =>
          Promise.resolve({
            assembly: { name: 'a', sequence: { trackId: 't' } },
            tracks: [],
            text_search_adapters: [],
            default_track_ids: [],
          }),
      },
    }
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
    const alert = await screen.findByRole('alert')
    expect(alert.textContent).toContain('The genome view failed to load. Reload the page.')
    expect(screen.getByRole('button', { name: 'Reload' })).toBeTruthy()
    expect(screen.queryByRole('status')).toBeNull()
  })
})
