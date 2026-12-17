// @vitest-environment jsdom
import { useEffect } from 'react'
import { act, render, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { Link, MemoryRouter, useLocation, useNavigate } from 'react-router'
import { describe, expect, it, vi } from 'vitest'
import { ApiProvider, type Api } from '../../src/api/ApiContext'
import type { Assembly } from '../../src/api/catalog'
import { ApiFailure } from '../../src/api/errors'
import GenomePage from '../../src/genome/GenomePage'
import { formatLocation, type Region } from '../../src/genome/location'
import { fakeAccounts, fakeComments } from '../support/fakeApi'

// GenomePage is under test, not the view: a stand-in that shows what it was given and counts mounts.
const mounts: string[] = []
const navigateCalls: Region[] = []
const views: {
  accession: string
  initialLocation: Region
  onLocationChange?: (r: Region) => void
  thread?: string
  onOpenThread?: (id: string) => void
  onCloseThread?: () => void
}[] = []
vi.mock('../../src/genome/AssemblyView', () => ({
  AssemblyView: ({
    assembly,
    initialLocation,
    onLocationChange,
    thread,
    onOpenThread,
    onCloseThread,
    registerNavigate,
  }: {
    registerNavigate?: (go: ((region: Region) => void) | undefined) => void
    assembly: Assembly
    initialLocation: Region
    onLocationChange?: (r: Region) => void
    thread?: string
    onOpenThread?: (id: string) => void
    onCloseThread?: () => void
  }) => {
    views.push({
      accession: assembly.accession,
      initialLocation,
      onLocationChange,
      thread,
      onOpenThread,
      onCloseThread,
    })
    useEffect(() => {
      mounts.push(assembly.accession)
    }, [assembly.accession])
    useEffect(() => {
      registerNavigate?.((r) => navigateCalls.push(r))
      return () => registerNavigate?.(undefined)
    }, [registerNavigate])
    return (
      <p>
        {assembly.accession} at {formatLocation(initialLocation)}
      </p>
    )
  },
}))

function assembly(accession: string, organism: string, name: string): Assembly {
  return {
    accession,
    name,
    source: 'NCBI RefSeq',
    organism: { scientific_name: organism, taxon_id: 1 },
    sequences: [
      { name: 'NC_000001.1', length: 1000, aliases: ['1'] },
      { name: 'NC_000002.1', length: 200_000, aliases: ['2'] },
    ],
    annotation_sets: [],
  }
}

const first = assembly('GCF_000000001.1', 'Culex quinquefasciatus', 'VPISU')
const second = assembly('GCF_000000002.1', 'Aedes aegypti', 'AaegL5')

function renderPage(
  url: string,
  listAssemblies: (signal: AbortSignal) => Promise<Assembly[]>,
): { listAssemblies: typeof listAssemblies; unmount: () => void } {
  const fn = vi.fn(listAssemblies)
  const api: Api = {
    comments: fakeComments(),
    accounts: fakeAccounts(),
    catalog: { listAssemblies: fn, getJBrowseConfig: () => Promise.reject(new Error('unused')) },
  }
  const { unmount } = render(
    <ApiProvider api={api}>
      <MemoryRouter initialEntries={[url]}>
        <GenomePage />
      </MemoryRouter>
    </ApiProvider>,
  )
  return { listAssemblies: fn, unmount }
}

const list =
  (...a: Assembly[]) =>
  () =>
    Promise.resolve(a)

describe('GenomePage', () => {
  it('shows a loading status and no assembly title yet', () => {
    renderPage('/', () => new Promise<Assembly[]>(() => undefined))
    expect(screen.getByRole('status').textContent).toBe('Loading assemblies…')
    expect(document.title).not.toContain('·')
  })

  it('shows an alert with the failure message and Retry on failure', async () => {
    renderPage('/', () => Promise.reject(new ApiFailure(503, 'Database down', 'unavailable')))
    const alert = await screen.findByRole('alert')
    expect(alert.textContent).toContain('Could not load the assembly list.')
    expect(alert.textContent).toContain('Database down')
    expect(screen.getByRole('button', { name: 'Retry' })).toBeTruthy()
  })

  it('Retry fetches again and shows the result', async () => {
    const user = userEvent.setup()
    const fn = vi
      .fn<(s: AbortSignal) => Promise<Assembly[]>>()
      .mockRejectedValueOnce(new ApiFailure(0, 'Failed to fetch'))
      .mockResolvedValueOnce([first])
    renderPage('/', fn)
    await user.click(await screen.findByRole('button', { name: 'Retry' }))
    expect(await screen.findByRole('region', { name: 'Genome view' })).toBeTruthy()
    expect(fn).toHaveBeenCalledTimes(2)
    expect(screen.queryByRole('alert')).toBeNull()
  })

  it('explains an empty catalog', async () => {
    renderPage('/', list())
    expect(await screen.findByText(/No assemblies are imported yet/)).toBeTruthy()
    expect(screen.queryByRole('region', { name: 'Genome view' })).toBeNull()
  })

  it('opens the first assembly by default, at its default location', async () => {
    renderPage('/', list(first, second))
    const view = await screen.findByRole('region', { name: 'Genome view' })
    expect(view.textContent).toContain('GCF_000000001.1')
    expect(view.textContent).toContain('NC_000001.1:1..1000')
    expect(screen.getByRole('heading', { level: 2 }).textContent).toBe('Culex quinquefasciatus VPISU')
    expect(screen.queryByRole('status')).toBeNull()
    await waitFor(() => {
      expect(document.title).toBe('Culex quinquefasciatus VPISU · Genome Browser')
    })
  })

  it('opens the assembly named in ?assembly', async () => {
    renderPage('/?assembly=GCF_000000002.1', list(first, second))
    const view = await screen.findByRole('region', { name: 'Genome view' })
    expect(view.textContent).toContain('GCF_000000002.1')
    await waitFor(() => {
      expect(document.title).toBe('Aedes aegypti AaegL5 · Genome Browser')
    })
  })

  it('reports an unknown assembly with a link to the default', async () => {
    renderPage('/?assembly=GCF_999999999.1', list(first))
    expect(await screen.findByText('Assembly GCF_999999999.1 is not available.')).toBeTruthy()
    const link = screen.getByRole('link', { name: 'Open the default assembly' })
    expect(link.getAttribute('href')).toBe('/')
    expect(screen.queryByRole('region', { name: 'Genome view' })).toBeNull()
  })

  it('resolves an alias in ?loc to the canonical name', async () => {
    renderPage('/?loc=2:1,001..2,000', list(first))
    const view = await screen.findByRole('region', { name: 'Genome view' })
    expect(view.textContent).toContain('NC_000002.1:1001..2000')
    expect(screen.queryByRole('status')).toBeNull()
  })

  it('clamps ?loc to the sequence length', async () => {
    renderPage('/?loc=NC_000001.1:10..99999', list(first))
    const view = await screen.findByRole('region', { name: 'Genome view' })
    expect(view.textContent).toContain('NC_000001.1:10..1000')
  })

  it.each(['garbage', 'nope:1..10', 'NC_000001.1:1001..1100', 'NC_000001.1:0..5'])(
    'falls back to the default with a notice for ?loc=%s',
    async (loc) => {
      renderPage(`/?loc=${encodeURIComponent(loc)}`, list(first))
      const view = await screen.findByRole('region', { name: 'Genome view' })
      expect(view.textContent).toContain('NC_000001.1:1..1000')
      const notice = screen.getByRole('status')
      expect(notice.textContent).toContain(loc)
      expect(notice.textContent).toContain('NC_000001.1:1..1000')
    },
  )

  it('treats an empty ?assembly= as absent', async () => {
    renderPage('/?assembly=', list(first, second))
    const view = await screen.findByRole('region', { name: 'Genome view' })
    expect(view.textContent).toContain('GCF_000000001.1')
    expect(screen.queryByText(/is not available/)).toBeNull()
  })

  it('reports an unknown assembly even when a valid ?loc is given', async () => {
    renderPage('/?assembly=unknown&loc=NC_000001.1:1..10', list(first))
    expect(await screen.findByText('Assembly unknown is not available.')).toBeTruthy()
    expect(screen.queryByRole('region', { name: 'Genome view' })).toBeNull()
  })

  it('shows an alert for an assembly with no sequences instead of crashing', async () => {
    renderPage('/', list({ ...first, sequences: [] }))
    const alert = await screen.findByRole('alert')
    expect(alert.textContent).toBe('Assembly GCF_000000001.1 has no sequences.')
    expect(screen.queryByRole('region', { name: 'Genome view' })).toBeNull()
  })

  it('restores the default document title after unmount', async () => {
    const original = document.createElement('title')
    original.textContent = 'Genome Browser'
    document.head.append(original)
    try {
      const { unmount } = renderPage('/', list(first))
      await waitFor(() => {
        expect(document.title).toBe('Culex quinquefasciatus VPISU · Genome Browser')
      })
      unmount()
      await waitFor(() => {
        expect(document.title).toBe('Genome Browser')
      })
    } finally {
      original.remove()
    }
  })

  it('remounts the view when the assembly changes', async () => {
    const user = userEvent.setup()
    mounts.length = 0
    const api: Api = {
      comments: fakeComments(),
      accounts: fakeAccounts(),
      catalog: {
        listAssemblies: () => Promise.resolve([first, second]),
        getJBrowseConfig: () => Promise.reject(new Error('unused')),
      },
    }
    render(
      <ApiProvider api={api}>
        <MemoryRouter initialEntries={['/']}>
          <Link to="/?assembly=GCF_000000002.1">switch</Link>
          <GenomePage />
        </MemoryRouter>
      </ApiProvider>,
    )
    await screen.findByText(/GCF_000000001\.1 at /)
    await user.click(screen.getByRole('link', { name: 'switch' }))
    await screen.findByText(/GCF_000000002\.1 at /)
    expect(mounts).toEqual(['GCF_000000001.1', 'GCF_000000002.1'])
    expect(screen.queryByText(/GCF_000000001\.1 at /)).toBeNull()
  })

  describe('assembly switcher', () => {
    function Probe() {
      const location = useLocation()
      const navigate = useNavigate()
      return (
        <>
          <output data-testid="url">{location.pathname + location.search}</output>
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

    function renderWithProbe(url: string, listAssemblies: () => Promise<Assembly[]>, before?: string) {
      const api: Api = {
        comments: fakeComments(),
        accounts: fakeAccounts(),
        catalog: { listAssemblies, getJBrowseConfig: () => Promise.reject(new Error('unused')) },
      }
      render(
        <ApiProvider api={api}>
          <MemoryRouter initialEntries={before === undefined ? [url] : [before, url]}>
            <Probe />
            <GenomePage />
          </MemoryRouter>
        </ApiProvider>,
      )
    }

    const url = () => screen.getByTestId('url').textContent

    it('shows the switcher with the current assembly selected', async () => {
      renderWithProbe('/?assembly=GCF_000000002.1', list(first, second))
      const select = await screen.findByRole<HTMLSelectElement>('combobox', { name: 'Genome' })
      expect(select.value).toBe('GCF_000000002.1')
      expect(within(select).getAllByRole('option')).toHaveLength(2)
    })

    it('selects the first assembly when none is requested', async () => {
      renderWithProbe('/', list(first, second))
      const select = await screen.findByRole<HTMLSelectElement>('combobox', { name: 'Genome' })
      expect(select.value).toBe('GCF_000000001.1')
    })

    it('switching drops loc, remounts the view at the default location, and Back undoes it', async () => {
      const user = userEvent.setup()
      mounts.length = 0
      renderWithProbe('/?assembly=GCF_000000001.1&loc=NC_000002.1:1001..2000', list(first, second))
      await screen.findByText('GCF_000000001.1 at NC_000002.1:1001..2000')

      await user.selectOptions(screen.getByRole('combobox', { name: 'Genome' }), 'GCF_000000002.1')
      await screen.findByText('GCF_000000002.1 at NC_000001.1:1..1000')
      expect(url()).toBe('/?assembly=GCF_000000002.1')
      expect(screen.queryByText(/GCF_000000001\.1 at /)).toBeNull()
      expect(mounts).toEqual(['GCF_000000001.1', 'GCF_000000002.1'])
      expect(screen.getByRole<HTMLSelectElement>('combobox', { name: 'Genome' }).value).toBe('GCF_000000002.1')

      await user.click(screen.getByRole('button', { name: 'back' }))
      await screen.findByText('GCF_000000001.1 at NC_000002.1:1001..2000')
      expect(url()).toBe('/?assembly=GCF_000000001.1&loc=NC_000002.1:1001..2000')
      expect(screen.getByRole<HTMLSelectElement>('combobox', { name: 'Genome' }).value).toBe('GCF_000000001.1')
    })

    describe('chromosome list', () => {
      const chromosome = () => screen.getByRole<HTMLSelectElement>('combobox', { name: 'Chromosome' })

      it("lists the chromosomes and selects the default location's one", async () => {
        renderWithProbe('/', list(first, second))
        await screen.findByRole('combobox', { name: 'Chromosome' })
        expect(
          within(chromosome())
            .getAllByRole('option')
            .map((o) => o.textContent),
        ).toEqual(['NC_000001.1 (1)', 'NC_000002.1 (2)'])
        expect(chromosome().value).toBe('NC_000001.1')
      })

      it('follows the chromosome in the URL loc', async () => {
        renderWithProbe('/?assembly=GCF_000000001.1&loc=NC_000002.1:1001..2000', list(first, second))
        await screen.findByRole('combobox', { name: 'Chromosome' })
        expect(chromosome().value).toBe('NC_000002.1')
      })

      it('resolves an alias in the URL loc to the canonical name', async () => {
        renderWithProbe('/?assembly=GCF_000000001.1&loc=2:1001..2000', list(first, second))
        await screen.findByRole('combobox', { name: 'Chromosome' })
        expect(chromosome().value).toBe('NC_000002.1')
        expect(screen.queryByRole('option', { name: 'Other sequence' })).toBeNull()
      })

      it('shows "Other sequence" for a scaffold in the loc', async () => {
        const withScaffold: Assembly = {
          ...first,
          sequences: [...first.sequences, { name: 'NW_000003.1', length: 900, aliases: [] }],
        }
        renderWithProbe('/?assembly=GCF_000000001.1&loc=NW_000003.1:1..500', list(withScaffold))
        await screen.findByRole('combobox', { name: 'Chromosome' })
        expect(screen.getByRole<HTMLOptionElement>('option', { name: 'Other sequence' }).selected).toBe(true)
      })

      it('is hidden when the assembly has no NC_ sequences', async () => {
        const scaffolds: Assembly = { ...first, sequences: [{ name: 'NW_000003.1', length: 900, aliases: [] }] }
        renderWithProbe('/', list(scaffolds))
        await screen.findByRole('combobox', { name: 'Genome' })
        expect(screen.queryByRole('combobox', { name: 'Chromosome' })).toBeNull()
      })

      it('choosing one calls the registered navigate with the whole sequence, with no history entry', async () => {
        const user = userEvent.setup()
        navigateCalls.length = 0
        renderWithProbe('/?assembly=GCF_000000001.1&thread=t1', list(first, second), '/earlier')
        await screen.findByRole('combobox', { name: 'Chromosome' })
        await waitFor(() => {
          expect(chromosome().value).toBe('NC_000001.1')
        })
        const before = url()
        await user.selectOptions(chromosome(), 'NC_000002.1')
        expect(navigateCalls).toEqual([{ refName: 'NC_000002.1', start: 0, end: 200_000 }])
        // The view owns the location and reports it back; the page itself changes neither URL nor history.
        expect(url()).toBe(before)
        expect(url()).toContain('thread=t1')
        // Nothing was pushed: one Back leaves the page for the entry before it.
        await user.click(screen.getByRole('button', { name: 'back' }))
        expect(url()).toBe('/earlier')
      })
    })

    it('is absent while loading', () => {
      renderWithProbe('/', () => new Promise<Assembly[]>(() => undefined))
      expect(screen.queryByRole('combobox')).toBeNull()
    })

    it('is absent after a load failure', async () => {
      renderWithProbe('/', () => Promise.reject(new ApiFailure(503, 'down', 'unavailable')))
      await screen.findByRole('alert')
      expect(screen.queryByRole('combobox')).toBeNull()
    })

    it('is absent for an empty catalog', async () => {
      renderWithProbe('/', list())
      await screen.findByText(/No assemblies are imported yet/)
      expect(screen.queryByRole('combobox')).toBeNull()
    })

    it('is absent for an unknown assembly', async () => {
      renderWithProbe('/?assembly=GCF_999999999.1', list(first, second))
      await screen.findByText('Assembly GCF_999999999.1 is not available.')
      expect(screen.queryByRole('combobox')).toBeNull()
    })
  })

  describe('the URL follows the view', () => {
    function Probe() {
      const location = useLocation()
      const navigate = useNavigate()
      return (
        <>
          <output data-testid="url">{location.pathname + location.search}</output>
          <output data-testid="state">{JSON.stringify(location.state)}</output>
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

    function setup(url: string, entries: (string | { pathname: string; state: unknown })[] = [url]) {
      mounts.length = 0
      views.length = 0
      const api: Api = {
        comments: fakeComments(),
        accounts: fakeAccounts(),
        catalog: {
          listAssemblies: () => Promise.resolve([first, second]),
          getJBrowseConfig: () => Promise.reject(new Error('unused')),
        },
      }
      render(
        <ApiProvider api={api}>
          <MemoryRouter initialEntries={entries} initialIndex={entries.length - 1}>
            <Probe />
            <GenomePage />
          </MemoryRouter>
        </ApiProvider>,
      )
    }
    const url = () => screen.getByTestId('url').textContent
    const region = (start: number, end: number): Region => ({ refName: 'NC_000001.1', start, end })
    const latest = () => {
      const v = views.at(-1)
      if (!v?.onLocationChange) throw new Error('no view callback')
      return v.onLocationChange
    }

    it('writes assembly and loc when the view reports a region', async () => {
      setup('/')
      await screen.findByText(/GCF_000000001\.1 at /)
      act(() => {
        latest()(region(99, 500))
      })
      expect(url()).toBe('/?assembly=GCF_000000001.1&loc=NC_000001.1%3A100..500')
    })

    it('replaces the history entry: Back goes to the entry before, not the previous loc', async () => {
      const user = userEvent.setup()
      setup('/?assembly=GCF_000000001.1', ['/elsewhere', '/?assembly=GCF_000000001.1'])
      await screen.findByText(/GCF_000000001\.1 at /)
      act(() => {
        latest()(region(99, 500))
      })
      act(() => {
        latest()(region(199, 600))
      })
      expect(url()).toBe('/?assembly=GCF_000000001.1&loc=NC_000001.1%3A200..600')
      await user.click(screen.getByRole('button', { name: 'back' }))
      expect(url()).toBe('/elsewhere')
    })

    it('keeps location.state (a one-off notice) when the URL follows the view', async () => {
      setup('/', [{ pathname: '/', state: { notice: 'Your account has been deleted.' } }])
      await screen.findByText(/GCF_000000001\.1 at /)
      act(() => {
        latest()(region(99, 500))
      })
      expect(url()).toContain('loc=NC_000001.1')
      expect(screen.getByTestId('state').textContent).toBe('{"notice":"Your account has been deleted."}')
    })

    describe('the open thread (?thread=)', () => {
      const T1 = '11111111-1111-4111-8111-111111111111'
      const T2 = '22222222-2222-4222-8222-222222222222'
      const open = (id: string) => {
        act(() => {
          views.at(-1)?.onOpenThread?.(id)
        })
      }
      const close = () => {
        act(() => {
          views.at(-1)?.onCloseThread?.()
        })
      }
      const thread = () => views.at(-1)?.thread

      it('is passed through to the view', async () => {
        setup(`/?assembly=GCF_000000001.1&thread=${T1}`)
        await screen.findByText(/GCF_000000001\.1 at /)
        expect(thread()).toBe(T1)
      })

      it('is undefined without the parameter', async () => {
        setup('/')
        await screen.findByText(/GCF_000000001\.1 at /)
        expect(thread()).toBeUndefined()
      })

      it('opening writes ?thread= and the view receives it', async () => {
        setup('/')
        await screen.findByText(/GCF_000000001\.1 at /)
        open(T1)
        expect(url()).toContain(`thread=${T1}`)
        expect(thread()).toBe(T1)
      })

      it('opening pushes, so Back closes the thread; closing pushes too, so Back reopens it', async () => {
        const user = userEvent.setup()
        setup('/?assembly=GCF_000000001.1')
        await screen.findByText(/GCF_000000001\.1 at /)
        open(T1)
        expect(thread()).toBe(T1)
        await user.click(screen.getByRole('button', { name: 'back' }))
        expect(url()).toBe('/?assembly=GCF_000000001.1')
        expect(thread()).toBeUndefined()
        open(T1)
        close()
        expect(url()).not.toContain('thread=')
        await user.click(screen.getByRole('button', { name: 'back' }))
        expect(thread()).toBe(T1)
      })

      it('opening another thread replaces the id (one push) and keeps the other parameters', async () => {
        setup(`/?assembly=GCF_000000001.1&loc=NC_000001.1:100..500&x=1&thread=${T1}`)
        await screen.findByText(/GCF_000000001\.1 at /)
        open(T2)
        const params = new URLSearchParams(url().split('?')[1])
        expect(params.get('thread')).toBe(T2)
        expect(params.get('assembly')).toBe('GCF_000000001.1')
        expect(params.get('loc')).toBe('NC_000001.1:100..500')
        expect(params.get('x')).toBe('1')
      })

      it('closing removes only thread and keeps the rest', async () => {
        setup(`/?assembly=GCF_000000001.1&loc=NC_000001.1:100..500&x=1&thread=${T1}`)
        await screen.findByText(/GCF_000000001\.1 at /)
        close()
        const params = new URLSearchParams(url().split('?')[1])
        expect(params.has('thread')).toBe(false)
        expect(params.get('loc')).toBe('NC_000001.1:100..500')
        expect(params.get('x')).toBe('1')
      })

      it('keeps location.state when opening and closing', async () => {
        setup('/', [{ pathname: '/', state: { notice: 'kept' } }])
        await screen.findByText(/GCF_000000001\.1 at /)
        open(T1)
        expect(screen.getByTestId('state').textContent).toBe('{"notice":"kept"}')
        close()
        expect(screen.getByTestId('state').textContent).toBe('{"notice":"kept"}')
      })

      it('the view reporting a region keeps the open thread', async () => {
        setup(`/?assembly=GCF_000000001.1&thread=${T1}`)
        await screen.findByText(/GCF_000000001\.1 at /)
        act(() => {
          latest()(region(99, 500))
        })
        expect(url()).toContain(`thread=${T1}`)
        expect(url()).toContain('loc=NC_000001.1')
      })

      it('the genome switcher drops the thread', async () => {
        const user = userEvent.setup()
        setup(`/?assembly=GCF_000000001.1&loc=NC_000001.1:1..10&thread=${T1}`)
        await screen.findByText(/GCF_000000001\.1 at /)
        await user.selectOptions(screen.getByRole('combobox', { name: 'Genome' }), 'GCF_000000002.1')
        await screen.findByText(/GCF_000000002\.1 at /)
        expect(url()).toBe('/?assembly=GCF_000000002.1')
        expect(thread()).toBeUndefined()
      })
    })

    describe('remembering the place per genome', () => {
      const A = 'GCF_000000001.1'
      const B = 'GCF_000000002.1'
      const pick = (user: ReturnType<typeof userEvent.setup>, acc: string) =>
        user.selectOptions(screen.getByRole('combobox', { name: 'Genome' }), acc)
      const locParam = () => new URLSearchParams(url().split('?')[1]).get('loc')
      const assemblyParam = () => new URLSearchParams(url().split('?')[1]).get('assembly')

      it('A to B to A through the select returns to the last place reported on A', async () => {
        const user = userEvent.setup()
        setup('/')
        await screen.findByText(/GCF_000000001\.1 at /)
        act(() => {
          latest()(region(99, 500))
        })
        await pick(user, B)
        await screen.findByText(/GCF_000000002\.1 at /)
        await pick(user, A)
        await screen.findByText(/GCF_000000001\.1 at NC_000001\.1:100\.\.500/)
        expect(assemblyParam()).toBe(A)
        expect(locParam()).toBe('NC_000001.1:100..500')
        expect(views.at(-1)?.initialLocation).toEqual(region(99, 500))
      })

      it('a never-visited genome opens without loc', async () => {
        const user = userEvent.setup()
        setup('/')
        await screen.findByText(/GCF_000000001\.1 at /)
        act(() => {
          latest()(region(99, 500))
        })
        await pick(user, B)
        await screen.findByText(/GCF_000000002\.1 at NC_000001\.1:1\.\.1000/)
        expect(url()).toBe('/?assembly=GCF_000000002.1')
      })

      it('places are kept per genome, not mixed', async () => {
        const user = userEvent.setup()
        setup('/')
        await screen.findByText(/GCF_000000001\.1 at /)
        act(() => {
          latest()(region(99, 500))
        })
        await pick(user, B)
        await screen.findByText(/GCF_000000002\.1 at /)
        act(() => {
          latest()(region(9, 20))
        })
        expect(locParam()).toBe('NC_000001.1:10..20')
        await pick(user, A)
        await screen.findByText(/GCF_000000001\.1 at NC_000001\.1:100\.\.500/)
        expect(locParam()).toBe('NC_000001.1:100..500')
        await pick(user, B)
        await screen.findByText(/GCF_000000002\.1 at NC_000001\.1:10\.\.20/)
        expect(locParam()).toBe('NC_000001.1:10..20')
      })

      it('drops the thread but restores the place', async () => {
        const user = userEvent.setup()
        const T = '11111111-1111-4111-8111-111111111111'
        setup(`/?assembly=${A}&thread=${T}`)
        await screen.findByText(/GCF_000000001\.1 at /)
        act(() => {
          latest()(region(99, 500))
        })
        await pick(user, B)
        await screen.findByText(/GCF_000000002\.1 at /)
        await pick(user, A)
        await screen.findByText(/GCF_000000001\.1 at NC_000001\.1:100\.\.500/)
        expect(url()).not.toContain('thread=')
        expect(views.at(-1)?.thread).toBeUndefined()
      })

      it('a place reported after Back updates the memory', async () => {
        const user = userEvent.setup()
        setup('/')
        await screen.findByText(/GCF_000000001\.1 at /)
        act(() => {
          latest()(region(99, 500))
        })
        await pick(user, B)
        await screen.findByText(/GCF_000000002\.1 at /)
        await user.click(screen.getByRole('button', { name: 'back' }))
        await screen.findByText(/GCF_000000001\.1 at NC_000001\.1:100\.\.500/)
        act(() => {
          latest()(region(199, 600))
        })
        expect(locParam()).toBe('NC_000001.1:200..600')
        await pick(user, B)
        await screen.findByText(/GCF_000000002\.1 at /)
        await pick(user, A)
        await screen.findByText(/GCF_000000001\.1 at NC_000001\.1:200\.\.600/)
        expect(locParam()).toBe('NC_000001.1:200..600')
      })

      it('a place reported while the URL already matches is still remembered', async () => {
        const user = userEvent.setup()
        setup(`/?assembly=${A}&loc=NC_000001.1:100..500`)
        await screen.findByText(/GCF_000000001\.1 at /)
        act(() => {
          latest()(region(99, 500))
        })
        await pick(user, B)
        await screen.findByText(/GCF_000000002\.1 at /)
        await pick(user, A)
        await screen.findByText(/GCF_000000001\.1 at NC_000001\.1:100\.\.500/)
      })
    })

    it('does not write when the loc is unchanged', async () => {
      const user = userEvent.setup()
      setup('/?assembly=GCF_000000001.1&loc=NC_000001.1:100..500', [
        '/elsewhere',
        '/?assembly=GCF_000000001.1&loc=NC_000001.1:100..500',
      ])
      await screen.findByText(/GCF_000000001\.1 at /)
      act(() => {
        latest()(region(99, 500))
      })
      // Untouched URL text (a write would re-encode the colon), and still one entry on top of /elsewhere.
      expect(url()).toBe('/?assembly=GCF_000000001.1&loc=NC_000001.1:100..500')
      await user.click(screen.getByRole('button', { name: 'back' }))
      expect(url()).toBe('/elsewhere')
    })

    it('does not remount the view, and its initialLocation stays what it opened with', async () => {
      setup('/')
      await screen.findByText(/GCF_000000001\.1 at NC_000001\.1:1\.\.1000/)
      act(() => {
        latest()(region(99, 500))
      })
      act(() => {
        latest()(region(199, 600))
      })
      expect(url()).toContain('loc=NC_000001.1')
      expect(mounts).toEqual(['GCF_000000001.1'])
      expect(views.at(-1)?.initialLocation).toEqual(region(0, 1000))
      expect(screen.getByText(/GCF_000000001\.1 at NC_000001\.1:1\.\.1000/)).toBeTruthy()
    })

    it('keeps the off-assembly notice and the opening location after the URL is rewritten', async () => {
      setup('/?loc=Bogus:1..5')
      await screen.findByText(/is not on this assembly/)
      act(() => {
        latest()(region(99, 500))
      })
      expect(url()).toBe('/?loc=NC_000001.1%3A100..500&assembly=GCF_000000001.1')
      expect(screen.getByText(/is not on this assembly/).textContent).toContain('Bogus:1..5')
      expect(views.at(-1)?.initialLocation).toEqual(region(0, 1000))
      expect(mounts).toEqual(['GCF_000000001.1'])
    })

    it('keeps unrelated query parameters when writing the location', async () => {
      setup('/?assembly=GCF_000000001.1&x=1')
      await screen.findByText(/GCF_000000001\.1 at /)
      act(() => {
        latest()(region(99, 500))
      })
      const params = new URLSearchParams(url().split('?')[1])
      expect(params.get('x')).toBe('1')
      expect(params.get('assembly')).toBe('GCF_000000001.1')
      expect(params.get('loc')).toBe('NC_000001.1:100..500')
    })

    it('switching assembly resets what the page opened with: no stale notice, B at its default', async () => {
      const user = userEvent.setup()
      setup('/?assembly=GCF_000000001.1&loc=Bogus:1..5')
      expect((await screen.findByText(/is not on this assembly/)).textContent).toContain('Bogus:1..5')
      await user.selectOptions(screen.getByRole('combobox', { name: 'Genome' }), 'GCF_000000002.1')
      await screen.findByText('GCF_000000002.1 at NC_000001.1:1..1000')
      expect(url()).toBe('/?assembly=GCF_000000002.1')
      expect(screen.queryByText(/is not on this assembly/)).toBeNull()
      expect(views.at(-1)?.initialLocation).toEqual(region(0, 1000))
    })

    it('after a switch the new view writes its region under the new assembly', async () => {
      const user = userEvent.setup()
      setup('/')
      await screen.findByText(/GCF_000000001\.1 at /)
      await user.selectOptions(screen.getByRole('combobox', { name: 'Genome' }), 'GCF_000000002.1')
      await screen.findByText(/GCF_000000002\.1 at /)
      expect(url()).toBe('/?assembly=GCF_000000002.1')
      expect(mounts).toEqual(['GCF_000000001.1', 'GCF_000000002.1'])
      // The real view cancels its debouncer on unmount, so an old callback cannot fire after a
      // switch (covered by the e2e specs); here the new view's callback must carry B.
      act(() => {
        latest()(region(9, 20))
      })
      expect(url()).toBe('/?assembly=GCF_000000002.1&loc=NC_000001.1%3A10..20')
    })
  })

  it('aborts the catalog request on unmount', () => {
    let signal: AbortSignal | undefined
    const { unmount } = renderPage('/', (s) => {
      signal = s
      return new Promise<Assembly[]>(() => undefined)
    })
    expect(signal?.aborted).toBe(false)
    unmount()
    expect(signal?.aborted).toBe(true)
  })
})
