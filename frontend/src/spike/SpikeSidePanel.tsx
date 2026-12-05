import { useState } from 'react'
import { observer } from 'mobx-react'
import { spikeLog, spikeStore } from './spikeStore.ts'

const MARKER_TRACK_ID = 'spike-markers'
// 'reload' | 'clearCache': switch here to try the fallbacks from the design
const REFRESH_PATH: 'reload' | 'clearCache' = 'reload'

interface Reloadable {
  reload: () => void
}
interface SpikeView {
  tracks: { configuration: { trackId: string }; displays: Reloadable[] }[]
}

async function refreshMarkers(view: SpikeView) {
  spikeLog(`refresh path: ${REFRESH_PATH}`)
  if (REFRESH_PATH === 'clearCache') {
    const { clearAdapterCache } = await import('@jbrowse/core/data_adapters/dataAdapterCache')
    clearAdapterCache()
  }
  view.tracks
    .filter((t) => t.configuration.trackId === MARKER_TRACK_ID)
    .flatMap((t) => t.displays)
    .forEach((d) => d.reload())
}

export const SpikeSidePanel = observer(function SpikeSidePanel({ view }: { view: SpikeView | undefined }) {
  const [count, setCount] = useState(0)

  const addMarker = async () => {
    const region = spikeStore.lastSelection?.regions[0]
    if (!region || !view) {
      spikeLog('add marker: no selection yet (use rubber-band -> Spike: comment on range)')
      return
    }
    const body = {
      refName: region.refName,
      start: Math.floor(region.start),
      end: Math.ceil(region.end),
      label: `marker ${Date.now() % 100000}`,
    }
    const res = await fetch('/spike-api/features', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(body),
    })
    spikeLog(`POST -> ${res.status}`)
    await refreshMarkers(view)
  }

  return (
    <aside style={{ fontFamily: 'monospace', fontSize: 12, padding: 8, borderLeft: '1px solid #ccc', overflow: 'auto' }}>
      <h3>Spike panel (4a fallback)</h3>
      <button onClick={() => setCount((c) => c + 1)}>React counter: {count}</button>{' '}
      <button onClick={() => void addMarker()}>Add marker</button>
      <h4>lastSelection</h4>
      <pre>{JSON.stringify(spikeStore.lastSelection, null, 2) ?? 'none'}</pre>
      <h4>lastFeature</h4>
      <pre>{JSON.stringify(spikeStore.lastFeature, null, 2) ?? 'none'}</pre>
      <h4>CSP violations ({spikeStore.cspViolations.length})</h4>
      <pre>{spikeStore.cspViolations.join('\n')}</pre>
      <h4>log</h4>
      <pre>{spikeStore.log.join('\n')}</pre>
    </aside>
  )
})
