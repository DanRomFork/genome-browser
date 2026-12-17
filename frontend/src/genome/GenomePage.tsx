import { useCallback, useRef, useState } from 'react'
import { Link, useLocation, useSearchParams } from 'react-router'
import { useApi } from '../api/ApiContext'
import type { Assembly } from '../api/catalog'
import { AssemblySwitcher } from './AssemblySwitcher'
import { AssemblyView } from './AssemblyView'
import { defaultLocation, formatLocation, parseLocation, resolveLocation, type Region } from './location'
import { useAsync } from './useAsync'

export default function GenomePage() {
  const { catalog } = useApi()
  const [params, setParams] = useSearchParams()
  const location = useLocation()
  // Last location the view reported per genome, so switching back returns to the same place. Not persisted.
  const lastLoc = useRef(new Map<string, string>())
  const navigate = useRef<((region: Region) => void) | undefined>(undefined)
  const registerNavigate = useCallback((go: ((region: Region) => void) | undefined) => {
    navigate.current = go
  }, [])
  const load = useCallback((signal: AbortSignal) => catalog.listAssemblies(signal), [catalog])
  const assemblies = useAsync(load)

  if (assemblies.status === 'loading') return <p role="status">Loading assemblies…</p>
  if (assemblies.status === 'error') {
    const message = assemblies.error instanceof Error ? assemblies.error.message : String(assemblies.error)
    return (
      <div role="alert">
        <p>Could not load the assembly list.</p>
        <p>{message}</p>
        <button type="button" onClick={assemblies.retry}>
          Retry
        </button>
      </div>
    )
  }

  const list = assemblies.value
  if (list.length === 0) {
    return <p>No assemblies are imported yet. Import one with the import command described in the README.</p>
  }

  // An empty ?assembly= counts as absent.
  const requested = params.get('assembly') || null
  const assembly = requested === null ? list[0] : list.find((a) => a.accession === requested)
  if (!assembly) {
    return (
      <>
        <title>Not available · Genome Browser</title>
        <p>Assembly {requested} is not available.</p>
        <p>
          <Link to="/">Open the default assembly</Link>
        </p>
      </>
    )
  }

  // The reference name in view, as the view last mirrored it into the URL; before that, where the page opens.
  const parsedLoc = parseLocation(params.get('loc') ?? '')
  const viewRefName =
    (parsedLoc && resolveLocation(parsedLoc, assembly.sequences)?.refName) ??
    (assembly.sequences.length > 0 ? defaultLocation(assembly.sequences).refName : '')

  // Push, not replace: Back closes the thread. Other parameters and location.state are kept.
  const setThread = (id: string | undefined) => {
    if (id !== undefined && id === params.get('thread')) return // already open: no duplicate history entry
    setParams(
      (prev) => {
        const next = new URLSearchParams(prev)
        if (id === undefined) next.delete('thread')
        else next.set('thread', id)
        return next
      },
      { state: location.state as unknown },
    )
  }

  return (
    <>
      {/* Push, not replace: switching genome is a navigation Back should undo. `loc` is the one remembered for that genome, if any; `thread` is dropped. */}
      <AssemblySwitcher
        assemblies={list}
        current={assembly.accession}
        onSelect={(accession) => {
          if (accession === assembly.accession) return
          const remembered = lastLoc.current.get(accession)
          setParams(remembered === undefined ? { assembly: accession } : { assembly: accession, loc: remembered })
        }}
        sequences={assembly.sequences}
        viewRefName={viewRefName}
        // The view owns its location, so this moves the view and the URL follows by replace, as for a pan or
        // "Show in view": the jump adds no history entry. `thread` stays open.
        onSelectChromosome={(s) => {
          navigate.current?.({ refName: s.name, start: 0, end: s.length })
        }}
      />
      <AssemblyPage
        key={assembly.accession}
        registerNavigate={registerNavigate}
        assembly={assembly}
        loc={params.get('loc')}
        thread={params.get('thread') ?? undefined}
        onOpenThread={(id) => {
          setThread(id)
        }}
        onCloseThread={() => {
          setThread(undefined)
        }}
        onLocationChange={(region) => {
          // The view owns its location: this only mirrors it into the URL (replace: panning adds no history entries).
          // Other query parameters are kept. Known limitation, as with the switcher: after panning with a thread open,
          // Back restores the pre-thread entry's loc while the view stays put, so the URL's loc is stale until the next pan.
          const loc = formatLocation(region)
          lastLoc.current.set(assembly.accession, loc)
          if (loc === params.get('loc')) return
          setParams(
            (prev) => {
              const next = new URLSearchParams(prev)
              next.set('assembly', assembly.accession)
              next.set('loc', loc)
              return next
            },
            // Keep location.state: a one-off notice (e.g. after deleting an account) must survive the URL update.
            { replace: true, state: location.state as unknown },
          )
        }}
      />
    </>
  )
}

function AssemblyPage({
  assembly,
  loc,
  thread,
  onOpenThread,
  onCloseThread,
  onLocationChange,
  registerNavigate,
}: {
  registerNavigate: (go: ((region: Region) => void) | undefined) => void
  assembly: Assembly
  loc: string | null
  thread: string | undefined
  onOpenThread: (id: string) => void
  onCloseThread: () => void
  onLocationChange: (r: Region) => void
}) {
  // The view and the notice are about the location the page opened with (keyed by accession), not the URL as the
  // view later rewrites it; otherwise the off-assembly notice would vanish once the view reports its region.
  const [openedWith] = useState(loc)
  // The spec does not forbid an empty list (an import always has one); never call defaultLocation on it.
  if (assembly.sequences.length === 0) {
    return <p role="alert">Assembly {assembly.accession} has no sequences.</p>
  }
  const fallback = defaultLocation(assembly.sequences)
  const parsed = openedWith === null ? undefined : parseLocation(openedWith)
  const resolved = parsed && resolveLocation(parsed, assembly.sequences)
  const location: Region = resolved ?? fallback
  const organism = assembly.organism.scientific_name

  return (
    <>
      <title>{`${organism} ${assembly.name} · Genome Browser`}</title>
      <h2>
        <i>{organism}</i> {assembly.name}
      </h2>
      {openedWith !== null && !resolved && (
        <p role="status">
          Location &lsquo;{openedWith}&rsquo; is not on this assembly; showing {formatLocation(fallback)} instead.
        </p>
      )}
      <section aria-label="Genome view">
        <AssemblyView
          key={assembly.accession}
          assembly={assembly}
          initialLocation={location}
          onLocationChange={onLocationChange}
          thread={thread}
          onOpenThread={onOpenThread}
          onCloseThread={onCloseThread}
          registerNavigate={registerNavigate}
        />
      </section>
    </>
  )
}
