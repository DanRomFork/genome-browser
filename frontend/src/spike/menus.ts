import { getSession, isSessionModelWithWidgets, type Feature } from '@jbrowse/core/util'
import type { MenuItem } from '@jbrowse/core/ui'
import { runInAction } from 'mobx'
import { spikeStore, spikeLog, type SpikeFeatureNode } from './spikeStore.ts'

function openWidget(self: unknown, payload: unknown) {
  const session = getSession(self as never)
  if (isSessionModelWithWidgets(session)) {
    session.showWidget(session.addWidget('SpikeThreadWidget', 'spikeThread', { payload }))
  } else {
    spikeLog('session has no widget support')
  }
}

function featureNode(f: Feature): SpikeFeatureNode {
  return {
    id: f.id(),
    type: f.get('type'),
    name: f.get('name'),
    start: f.get('start'),
    end: f.get('end'),
    strand: f.get('strand'),
    parentId: f.parent?.()?.id(),
    children: (f.children?.() ?? []).map(featureNode),
  }
}

interface RubberBandView {
  leftOffset: unknown
  rightOffset: unknown
  getSelectedRegions: (l: unknown, r: unknown) => { assemblyName: string; refName: string; start: number; end: number }[]
}

export function spikeRangeMenuItem(self: RubberBandView): MenuItem {
  return {
    label: 'Spike: comment on range',
    onClick: () => {
      const regions = self.getSelectedRegions(self.leftOffset, self.rightOffset)
      const fractional = regions.some((r) => !Number.isInteger(r.start) || !Number.isInteger(r.end))
      const rounding = fractional ? 'raw values are non-integer; consumer must floor(start) / ceil(end)' : undefined
      runInAction(() => {
        spikeStore.lastSelection = { regions, rounding }
      })
      spikeLog(`range: ${JSON.stringify(regions)}`)
      const payload =
        regions.length > 1
          ? { unavailable: 'Selection spans multiple regions; comments are unavailable', regions }
          : { regions, rounding }
      openWidget(self, payload)
    },
  }
}

export function spikeFeatureMenuItem(self: { contextMenuFeature: Feature | undefined }): MenuItem[] {
  // contextMenuFeature is cleared when the menu closes, so capture it while building the menu
  const feat = self.contextMenuFeature
  if (!feat) return []
  return [
    {
      label: 'Spike: comment on feature',
      onClick: () => {
        const node = featureNode(feat)
        runInAction(() => {
          spikeStore.lastFeature = node
        })
        spikeLog(`feature: ${node.id}`)
        openWidget(self, { feature: node })
      },
    },
  ]
}
