import * as jbrowse from '@jbrowse/react-linear-genome-view2'
import { StrictMode, useEffect, useState, type ComponentType } from 'react'
import { createRoot } from 'react-dom/client'
import ProbePlugin, { lastClick } from './ProbePlugin.ts'

// The inferred types of these two JBrowse exports (generated MST model types) lint as error-typed values under
// typescript-eslint strict-type-checked (no-unsafe-assignment), so they are cast once to the narrow shape used here.
const useCreateViewState = jbrowse.useCreateViewState as unknown as (options: Record<string, unknown>) => unknown
const JBrowseLinearGenomeView = jbrowse.JBrowseLinearGenomeView as unknown as ComponentType<{ viewState: unknown }>

const ACCESSION = 'GCF_000000001.1'
const LOCATION = 'NC_000001.1:1..5000'

interface ProbeConfig {
  assembly: Record<string, unknown>
  tracks: Record<string, unknown>[]
  text_search_adapters: Record<string, unknown>[]
  default_track_ids: string[]
}

document.addEventListener(
  'contextmenu',
  (event) => {
    lastClick.clientX = event.clientX
  },
  true,
)

// eslint-disable-next-line react-refresh/only-export-components
function Probe({ config }: { config: ProbeConfig }) {
  // Main-thread RPC: no makeWorkerInstance (worker-src is 'none').
  const state = useCreateViewState({
    assembly: config.assembly,
    tracks: config.tracks,
    aggregateTextSearchAdapters: config.text_search_adapters,
    location: LOCATION,
    plugins: [ProbePlugin],
    defaultSession: {
      name: 'probe',
      view: {
        id: 'probe-lgv',
        type: 'LinearGenomeView',
        tracks: config.default_track_ids.map((id) => ({
          id: `${id}-track`,
          type: 'FeatureTrack',
          configuration: id,
          displays: [{ id: `${id}-display`, type: 'LinearBasicDisplay', configuration: `${id}-LinearBasicDisplay` }],
        })),
      },
    },
  })
  return (
    <>
      <div style={{ width: 1000 }}>
        <JBrowseLinearGenomeView viewState={state} />
      </div>
      <pre data-testid="probe-result"></pre>
    </>
  )
}

// eslint-disable-next-line react-refresh/only-export-components
function Loader() {
  const [config, setConfig] = useState<ProbeConfig | string>()
  useEffect(() => {
    fetch(`/api/v1/assemblies/${ACCESSION}/jbrowse-config`)
      .then((r) => (r.ok ? (r.json() as Promise<ProbeConfig>) : Promise.reject(new Error(`HTTP ${String(r.status)}`))))
      .then(setConfig)
      .catch((e: unknown) => {
        setConfig(String(e))
      })
  }, [])
  if (config === undefined) return <p>Loading</p>
  if (typeof config === 'string') return <p>Probe config failed: {config}</p>
  return <Probe config={config} />
}

const container = document.getElementById('root')
if (!container) throw new Error('Missing #root element')
createRoot(container).render(
  <StrictMode>
    <Loader />
  </StrictMode>,
)
