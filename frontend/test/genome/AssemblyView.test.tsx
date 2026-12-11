// @vitest-environment jsdom
import { render, screen } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { Link, MemoryRouter, Route, Routes } from 'react-router'
import { describe, expect, it, vi } from 'vitest'
import { ApiProvider, type Api } from '../../src/api/ApiContext'
import type { Assembly, JBrowseConfig } from '../../src/api/catalog'
import { ApiFailure } from '../../src/api/errors'
import { AssemblyView } from '../../src/genome/AssemblyView'
import type { Region } from '../../src/genome/location'
import { fakeAccounts, fakeComments } from '../support/fakeApi'

vi.mock('../../src/genome/GenomeView', () => {
  return {
    default: ({ config, initialLocation }: { config: JBrowseConfig; initialLocation: Region }) => (
      <p>
        view {(config.assembly as { name: string }).name} at {initialLocation.refName}:{initialLocation.start}
      </p>
    ),
  }
})

const make = (accession: string): Assembly => ({
  accession,
  name: 'n',
  source: 's',
  organism: { scientific_name: 'Spikeus testensis', taxon_id: 1 },
  sequences: [{ name: 'NC_000001.1', length: 5000, aliases: [] }],
  annotation_sets: [],
})
const one = make('GCF_000000001.1')
const two = make('GCF_000000002.1')
const at: Region = { refName: 'NC_000001.1', start: 0, end: 5000 }

const configFor = (acc: string): JBrowseConfig => ({
  assembly: { name: acc, sequence: { trackId: `${acc}-refseq` } },
  tracks: [],
  text_search_adapters: [],
  default_track_ids: [],
})

function setup(getJBrowseConfig: (acc: string, s: AbortSignal) => Promise<JBrowseConfig>, assembly = one) {
  const fn = vi.fn(getJBrowseConfig)
  const api: Api = {
    comments: fakeComments(),
    accounts: fakeAccounts(),
    catalog: { listAssemblies: () => Promise.resolve([]), getJBrowseConfig: fn },
  }
  const utils = render(
    <ApiProvider api={api}>
      <MemoryRouter>
        <Routes>
          <Route path="/" element={<AssemblyView assembly={assembly} initialLocation={at} />} />
        </Routes>
        <Link to="/">home</Link>
      </MemoryRouter>
    </ApiProvider>,
  )
  return { fn, ...utils }
}

describe('AssemblyView', () => {
  it('shows one loading status while the config loads', () => {
    setup(() => new Promise(() => undefined))
    expect(screen.getAllByRole('status')).toHaveLength(1)
    expect(screen.getByRole('status').textContent).toBe('Loading the genome view…')
  })

  it('requests the config for the accession and renders the view with it', async () => {
    const { fn } = setup((acc) => Promise.resolve(configFor(acc)))
    expect(await screen.findByText('view GCF_000000001.1 at NC_000001.1:0')).toBeTruthy()
    expect(fn).toHaveBeenCalledTimes(1)
    expect(fn.mock.calls[0]?.[0]).toBe('GCF_000000001.1')
    expect(screen.queryByRole('status')).toBeNull()
  })

  it('treats a 404 as an unavailable assembly with a link to the default', async () => {
    setup(() => Promise.reject(new ApiFailure(404, 'No such assembly', 'not_found')))
    expect(await screen.findByText('Assembly GCF_000000001.1 is not available.')).toBeTruthy()
    expect(screen.getAllByRole('link', { name: 'Open the default assembly' })[0]?.getAttribute('href')).toBe('/')
    expect(screen.queryByRole('alert')).toBeNull()
  })

  it('shows an alert with the message for other failures, and Retry refetches', async () => {
    const user = userEvent.setup()
    let calls = 0
    const { fn } = setup((acc) =>
      ++calls === 1
        ? Promise.reject(new ApiFailure(503, 'Database down', 'unavailable'))
        : Promise.resolve(configFor(acc)),
    )
    const alert = await screen.findByRole('alert')
    expect(alert.textContent).toContain('Could not load the genome view configuration.')
    expect(alert.textContent).toContain('Database down')
    await user.click(screen.getByRole('button', { name: 'Retry' }))
    expect(await screen.findByText(/view GCF_000000001\.1/)).toBeTruthy()
    expect(fn).toHaveBeenCalledTimes(2)
    expect(screen.queryByRole('alert')).toBeNull()
  })

  it('does not treat a network failure as unavailable', async () => {
    setup(() => Promise.reject(new ApiFailure(0, 'Failed to fetch')))
    expect((await screen.findByRole('alert')).textContent).toContain('Failed to fetch')
  })

  it('does not treat a 404 without the not_found code as unavailable', async () => {
    setup(() => Promise.reject(new ApiFailure(404, 'HTTP 404')))
    expect((await screen.findByRole('alert')).textContent).toContain('HTTP 404')
    expect(screen.queryByText(/is not available/)).toBeNull()
  })

  it('aborts the config request on unmount', () => {
    let signal: AbortSignal | undefined
    const { unmount } = setup((_acc, s) => {
      signal = s
      return new Promise(() => undefined)
    })
    expect(signal?.aborted).toBe(false)
    unmount()
    expect(signal?.aborted).toBe(true)
  })

  it('fetches again for another accession and aborts the previous request', async () => {
    const signals: Record<string, AbortSignal> = {}
    const api: Api = {
      comments: fakeComments(),
      accounts: fakeAccounts(),
      catalog: {
        listAssemblies: () => Promise.resolve([]),
        getJBrowseConfig: (acc, s) => {
          signals[acc] = s
          return acc === one.accession ? new Promise(() => undefined) : Promise.resolve(configFor(acc))
        },
      },
    }
    const tree = (a: Assembly) => (
      <ApiProvider api={api}>
        <MemoryRouter>
          <AssemblyView key={a.accession} assembly={a} initialLocation={at} />
        </MemoryRouter>
      </ApiProvider>
    )
    const { rerender } = render(tree(one))
    rerender(tree(two))
    expect(signals[one.accession].aborted).toBe(true)
    expect(await screen.findByText(/view GCF_000000002\.1/)).toBeTruthy()
  })
})
