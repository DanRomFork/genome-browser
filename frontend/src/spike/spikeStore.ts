import { observable, runInAction } from 'mobx'

export interface SpikeFeatureNode {
  id: string
  type: unknown
  name: unknown
  start: number
  end: number
  strand: unknown
  parentId: string | undefined
  children: SpikeFeatureNode[]
}

export interface SpikeRegion {
  assemblyName: string
  refName: string
  start: number
  end: number
}

export interface SpikeSelection {
  regions: SpikeRegion[]
  rounding: string | undefined
}

interface SpikeStore {
  lastSelection: SpikeSelection | undefined
  lastFeature: SpikeFeatureNode | undefined
  cspViolations: string[]
  log: string[]
}

export const spikeStore = observable<SpikeStore>({
  lastSelection: undefined,
  lastFeature: undefined,
  cspViolations: [],
  log: [],
})

export function spikeLog(msg: string) {
  console.log(`[spike] ${msg}`)
  runInAction(() => {
    spikeStore.log.push(`${new Date().toISOString().slice(11, 23)} ${msg}`)
  })
}
