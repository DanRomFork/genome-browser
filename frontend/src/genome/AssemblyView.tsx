import { lazy, Suspense, useCallback, useEffect } from 'react'
import { Link } from 'react-router'
import { useApi } from '../api/ApiContext'
import type { Assembly } from '../api/catalog'
import { ApiFailure } from '../api/errors'
import { ErrorBoundary } from '../ErrorBoundary'
import type { Region } from './location'
import { useAsync } from './useAsync'

const loadGenomeView = () => import('./GenomeView')
const GenomeView = lazy(loadGenomeView)

const loading = <p role="status">Loading the genome view…</p>

export function AssemblyView({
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
}) {
  const { catalog } = useApi()
  const accession = assembly.accession
  const load = useCallback((signal: AbortSignal) => catalog.getJBrowseConfig(accession, signal), [catalog, accession])
  const config = useAsync(load)

  // Start the chunk download in parallel with the config request, not after it.
  useEffect(() => {
    loadGenomeView().catch(() => undefined) // the failure surfaces through the lazy component's boundary
  }, [])

  if (config.status === 'loading') return loading
  if (config.status === 'error') {
    if (config.error instanceof ApiFailure && config.error.code === 'not_found') {
      return (
        <>
          <p>Assembly {accession} is not available.</p>
          <p>
            <Link to="/">Open the default assembly</Link>
          </p>
        </>
      )
    }
    const message = config.error instanceof Error ? config.error.message : String(config.error)
    return (
      <div role="alert">
        <p>Could not load the genome view configuration.</p>
        <p>{message}</p>
        <button type="button" onClick={config.retry}>
          Retry
        </button>
      </div>
    )
  }

  return (
    <ErrorBoundary
      fallback={
        <div role="alert">
          <p>The genome view failed to load. Reload the page.</p>
          <button
            type="button"
            onClick={() => {
              window.location.reload()
            }}
          >
            Reload
          </button>
        </div>
      }
    >
      <Suspense fallback={loading}>
        <GenomeView
          assembly={assembly}
          config={config.value}
          initialLocation={initialLocation}
          onLocationChange={onLocationChange}
          thread={thread}
          onOpenThread={onOpenThread}
          onCloseThread={onCloseThread}
          registerNavigate={registerNavigate}
        />
      </Suspense>
    </ErrorBoundary>
  )
}
