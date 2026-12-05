import { JBrowseLinearGenomeView, useCreateViewState } from '@jbrowse/react-linear-genome-view2'
import { viewStateOptions } from './config.ts'
import { installCspLog } from './cspLog.ts'
import { SpikeSidePanel } from './SpikeSidePanel.tsx'

installCspLog()

export default function SpikeApp() {
  // main-thread RPC: no makeWorkerInstance
  const state = useCreateViewState(viewStateOptions)
  return (
    <div style={{ display: 'grid', gridTemplateColumns: '1fr 360px', height: '100vh' }}>
      <div style={{ overflow: 'auto' }}>
        <JBrowseLinearGenomeView viewState={state} />
      </div>
      <SpikeSidePanel view={state.session.view as never} />
    </div>
  )
}
