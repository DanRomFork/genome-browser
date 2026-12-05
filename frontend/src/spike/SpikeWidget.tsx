import { observer } from 'mobx-react'
import { ConfigurationSchema } from '@jbrowse/core/configuration'
import { ElementId } from '@jbrowse/core/util/types/mst'
import { types } from '@jbrowse/mobx-state-tree'
import { spikeStore } from './spikeStore.ts'

export const spikeWidgetConfigSchema = ConfigurationSchema('SpikeThreadWidget', {})

export const spikeWidgetStateModel = types.model('SpikeThreadWidget', {
  id: ElementId,
  type: types.literal('SpikeThreadWidget'),
  payload: types.frozen(),
})

export const SpikeWidget = observer(function SpikeWidget({ model }: { model: { payload: unknown } }) {
  return (
    <div style={{ padding: 8, fontFamily: 'monospace', fontSize: 12 }}>
      <h4>Spike thread widget</h4>
      <pre>{JSON.stringify(model.payload, null, 2)}</pre>
      <p>store.lastSelection: {JSON.stringify(spikeStore.lastSelection)}</p>
    </div>
  )
})
