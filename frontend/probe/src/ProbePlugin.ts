import Plugin from '@jbrowse/core/Plugin'
import type PluginManager from '@jbrowse/core/PluginManager'
import { DisplayType, ViewType } from '@jbrowse/core/pluggableElementTypes'
import type { MenuItem } from '@jbrowse/core/ui'
import { getContainingView, type Feature } from '@jbrowse/core/util'

export interface ProbeFeatureChild {
  gffId: string
  type: string
  start: number
  end: number
}

export interface ProbeResult {
  range?: { assemblyName: string; refName: string; start: number; end: number }[]
  feature?: {
    gffId: string | undefined
    uniqueId: string
    type: string
    name?: string
    start: number
    end: number
    strand: number
    parent?: { gffId: string; type: string }
    children: ProbeFeatureChild[]
    clickCoord: number | null
  }
}

interface RubberBandView {
  leftOffset: unknown
  rightOffset: unknown
  getSelectedRegions: (left: unknown, right: unknown) => NonNullable<ProbeResult['range']>
}

type Self = Record<string, unknown>
interface Extendable {
  stateModel: { extend: (init: (self: Self) => { views: Record<string, unknown> }) => Extendable['stateModel'] }
}

interface PxView {
  pxToBp: (px: number) => { coord: number }
}

interface ContextDisplay {
  contextMenuFeature: Feature | undefined
}

// Test-only: do not copy into F3 (stale when a menu is opened by keyboard). Set by main.tsx's capture-phase contextmenu listener.
export const lastClick: { clientX: number | undefined } = { clientX: undefined }

function show(result: ProbeResult): void {
  const pre = document.querySelector('[data-testid="probe-result"]')
  if (pre) pre.textContent = JSON.stringify(result)
}

function gffId(f: Feature): string {
  return String(f.get('id') ?? '')
}

function clickCoord(display: unknown): number | null {
  const view = getContainingView(display) as unknown as PxView
  const container = document.querySelector('[data-testid="tracksContainer"]')
  if (lastClick.clientX === undefined || !container) return null
  return view.pxToBp(lastClick.clientX - container.getBoundingClientRect().left).coord
}

function describe(feature: Feature, display: unknown): NonNullable<ProbeResult['feature']> {
  const parent = feature.parent?.()
  const name: unknown = feature.get('name')
  return {
    gffId: feature.get('id') as string | undefined,
    uniqueId: feature.id(),
    type: String(feature.get('type')),
    ...(typeof name === 'string' ? { name } : {}),
    start: feature.get('start'),
    end: feature.get('end'),
    strand: feature.get('strand') as number,
    ...(parent ? { parent: { gffId: gffId(parent), type: String(parent.get('type')) } } : {}),
    children: (feature.children?.() ?? []).map((c) => ({
      gffId: gffId(c),
      type: String(c.get('type')),
      start: c.get('start'),
      end: c.get('end'),
    })),
    clickCoord: clickCoord(display),
  }
}

function extendStateModel(
  el: unknown,
  kind: unknown,
  name: string,
  init: (self: Self) => Record<string, unknown>,
): unknown {
  if (el instanceof (kind as new () => object) && (el as { name: string }).name === name) {
    const target = el as unknown as Extendable
    target.stateModel = target.stateModel.extend((self) => ({ views: init(self) }))
  }
  return el
}

export default class ProbePlugin extends Plugin {
  name = 'ProbePlugin'

  install(pm: PluginManager): void {
    pm.addToExtensionPoint('Core-extendPluggableElement', (el: unknown) =>
      extendStateModel(el, ViewType, 'LinearGenomeView', (self) => {
        const superItems = self.rubberBandMenuItems as () => MenuItem[]
        const view = self as unknown as RubberBandView
        return {
          rubberBandMenuItems: (): MenuItem[] => [
            ...superItems(),
            {
              label: 'Probe: range',
              onClick: () => {
                show({ range: view.getSelectedRegions(view.leftOffset, view.rightOffset) })
              },
            },
          ],
        }
      }),
    )

    pm.addToExtensionPoint('Core-extendPluggableElement', (el: unknown) =>
      extendStateModel(el, DisplayType, 'LinearBasicDisplay', (self) => {
        const superItems = self.contextMenuItems as () => MenuItem[]
        return {
          contextMenuItems: (): MenuItem[] => {
            // contextMenuFeature is cleared when the menu closes, so capture it while the menu is built.
            const feature = (self as unknown as ContextDisplay).contextMenuFeature
            if (!feature) return superItems()
            return [
              ...superItems(),
              {
                label: 'Probe: feature',
                onClick: () => {
                  show({ feature: describe(feature, self) })
                },
              },
            ]
          },
        }
      }),
    )
  }
}
