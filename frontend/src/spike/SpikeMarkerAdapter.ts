import { ConfigurationSchema } from '@jbrowse/core/configuration'
import { BaseFeatureDataAdapter } from '@jbrowse/core/data_adapters/BaseAdapter'
import { ObservableCreate } from '@jbrowse/core/util/rxjs'
import SimpleFeature, { type Feature } from '@jbrowse/core/util/simpleFeature'
import type { Region } from '@jbrowse/core/util'
import { spikeLog } from './spikeStore.ts'

export const spikeMarkerConfigSchema = ConfigurationSchema(
  'SpikeMarkerAdapter',
  // defaultValue must differ from the track's value: a config equal to all defaults snapshots to {} and loses its type
  { endpoint: { type: 'string', defaultValue: '' } },
  { explicitlyTyped: true },
)

interface MarkerDto {
  id: string
  refName: string
  start: number
  end: number
  label: string
}

export class SpikeMarkerAdapter extends BaseFeatureDataAdapter {
  async getRefNames() {
    return ['ctgA', 'ctgB']
  }

  getFeatures(region: Region) {
    return ObservableCreate<Feature>(async (observer) => {
      try {
        const endpoint = this.getConf('endpoint') as string
        const qs = new URLSearchParams({
          refName: region.refName,
          start: String(Math.floor(region.start)),
          end: String(Math.ceil(region.end)),
        })
        spikeLog(`GET ${endpoint}?${qs.toString()}`)
        const res = await fetch(`${endpoint}?${qs.toString()}`)
        if (!res.ok) throw new Error(`HTTP ${res.status}`)
        const items = (await res.json()) as MarkerDto[]
        for (const m of items) {
          observer.next(
            new SimpleFeature({
              uniqueId: m.id,
              refName: m.refName,
              start: m.start,
              end: m.end,
              name: m.label,
            }),
          )
        }
        observer.complete()
      } catch (e) {
        observer.error(e)
      }
    })
  }

  freeResources() {}
}
