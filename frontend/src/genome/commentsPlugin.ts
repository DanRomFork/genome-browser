import { ConfigurationSchema } from '@jbrowse/core/configuration'
import { BaseFeatureDataAdapter } from '@jbrowse/core/data_adapters/BaseAdapter'
import Plugin from '@jbrowse/core/Plugin'
import type PluginManager from '@jbrowse/core/PluginManager'
import { AdapterType, DisplayType, ViewType } from '@jbrowse/core/pluggableElementTypes'
import { SimpleFeature, getContainingTrack, getContainingView, type Feature, type Region } from '@jbrowse/core/util'
import { ObservableCreate } from '@jbrowse/core/util/rxjs'
import type { MenuItem } from '@jbrowse/core/ui'
import type { CommentsBridge } from '../comments/bridge'
import { featureItems, type PlainFeature } from '../comments/featureParts'
import { markerCountText, parseMarkerId } from '../comments/markers'
import { COMMENTS_ADAPTER_TYPE, COMMENTS_TRACK_ID } from './viewOptions'

const configSchema = ConfigurationSchema(
  COMMENTS_ADAPTER_TYPE,
  { assembly: { type: 'string', defaultValue: '' }, instance: { type: 'string', defaultValue: '' } },
  { explicitlyTyped: true },
)

interface DisplayModel {
  selectFeature(feature: Feature): void
  contextMenuItems(): MenuItem[]
  trackMenuItems(): MenuItem[]
  contextMenuFeature: Feature | undefined
  setFeatureIdUnderMouse(id?: string): void
  setContextMenuFeature(feature: Feature | undefined): void
}

interface ViewModel {
  navTo(query: { refName: string; start: number; end: number }): void
}

interface RubberBandViewModel {
  leftOffset: unknown
  rightOffset: unknown
  getSelectedRegions(left: unknown, right: unknown): { refName: string; start: number; end: number }[]
  rubberBandMenuItems(): MenuItem[]
}

interface PxViewModel {
  pxToBp(px: number): { coord: number }
}

function trackIdOf(display: unknown): string {
  const track = getContainingTrack(display) as unknown as { configuration: { trackId: string } }
  return track.configuration.trackId
}

function isMarkerTrack(display: unknown): boolean {
  return trackIdOf(display) === COMMENTS_TRACK_ID
}

/** The base under the last right-click, or undefined when no click was recorded. Read while the menu is built. */
function clickedBase(display: unknown, bridge: CommentsBridge): number | undefined {
  const offset = bridge.contextPoint()
  if (offset === undefined) return undefined
  const view = getContainingView(display) as unknown as PxViewModel
  return Math.floor(view.pxToBp(offset).coord)
}

function plainFeature(feature: Feature): PlainFeature {
  const id: unknown = feature.get('id')
  return {
    id,
    start: feature.get('start'),
    end: feature.get('end'),
    hasParent: feature.parent?.() !== undefined,
    type: feature.get('type') as unknown,
    strand: feature.get('strand') as unknown,
    children: (feature.children?.() ?? []).map((c) => ({
      type: c.get('type') as unknown,
      start: c.get('start'),
      end: c.get('end'),
    })),
  }
}

/** "Comment on this …" items for a right-clicked annotation feature; the claim and span are fixed here, at menu build. */
function commentItems(display: unknown, feature: Feature, bridge: CommentsBridge | undefined): MenuItem[] {
  if (!bridge) return []
  const annotationSetId = bridge.annotationSetOfTrack(trackIdOf(display))
  if (annotationSetId === undefined) return []
  const refName = feature.get('refName')
  return featureItems(plainFeature(feature), clickedBase(display, bridge)).map((item) => ({
    label: item.label,
    onClick: () => {
      bridge.startDraft({
        kind: 'feature',
        region: { refName, start: item.start, end: item.end },
        claim: { annotationSetId, featureId: item.featureId, part: item.part },
      })
    },
  }))
}

function zoomToBin(display: unknown, feature: Feature): void {
  const view = getContainingView(display) as unknown as ViewModel
  view.navTo({
    refName: feature.get('refName'),
    start: feature.get('start'),
    end: feature.get('end'),
  })
}

function openMarker(display: unknown, feature: Feature, bridge: CommentsBridge | undefined): void {
  if (feature.get('kind') === 'bin') zoomToBin(display, feature)
  else bridge?.openThread(String(feature.get('threadId')))
}

/**
 * The comment-marker track: an adapter that asks the bridge for markers, and a display extension that sends marker
 * clicks to our panel instead of JBrowse's feature modal. The adapter runs on the main thread (main-thread RPC), so
 * the closure over the bridge is reachable; a web-worker RPC would need another design. Features carry no user text.
 */
export function createCommentsPlugin(): {
  plugin: new () => Plugin
  setBridge(bridge: CommentsBridge | undefined): void
} {
  const instance = crypto.randomUUID()
  let current: CommentsBridge | undefined
  const getBridge = () => current
  class CommentMarkersAdapter extends BaseFeatureDataAdapter {
    async getRefNames() {
      return Promise.resolve(getBridge()?.sequenceNames() ?? [])
    }

    // Density comes from the server's bins, so JBrowse never samples and never shows "zoom in".
    async getMultiRegionFeatureDensityStats() {
      return Promise.resolve({ featureDensity: 0 })
    }

    getFeatures(region: Region) {
      return ObservableCreate<Feature>(async (observer) => {
        const markers = (await getBridge()?.markers(region)) ?? []
        for (const m of markers) {
          observer.next(
            new SimpleFeature({
              uniqueId: m.uniqueId,
              refName: m.refName,
              start: m.start,
              end: m.end,
              kind: m.kind,
              ...(m.kind === 'thread' ? { threadId: m.threadId, label: m.label } : {}),
              countText: markerCountText(m),
            }),
          )
        }
        observer.complete()
      })
    }

    freeResources() {
      // nothing is held between requests
    }
  }

  class CommentsPlugin extends Plugin {
    name = 'CommentsPlugin'

    install(pluginManager: PluginManager) {
      pluginManager.addAdapterType(
        () => new AdapterType({ name: COMMENTS_ADAPTER_TYPE, configSchema, AdapterClass: CommentMarkersAdapter }),
      )
      // JBrowse keeps adapter instances by adapter config, for the whole page. Stamping each plugin's id into the
      // config gives every mount of the genome view its own adapter, so markers always reach the current bridge.
      pluginManager.addToExtensionPoint('Core-preProcessTrackConfig', (snapshot: unknown) => {
        const track = snapshot as { adapter?: { type?: string } }
        return track.adapter?.type === COMMENTS_ADAPTER_TYPE
          ? { ...track, adapter: { ...track.adapter, instance } }
          : snapshot
      })
      pluginManager.addToExtensionPoint('Core-extendPluggableElement', (element: unknown) => {
        if (element instanceof DisplayType && element.name === 'LinearBasicDisplay') {
          const type = element as unknown as {
            stateModel: { extend(init: (self: DisplayModel) => object): unknown }
          }
          type.stateModel = type.stateModel.extend((self) => {
            const superSelect = self.selectFeature.bind(self)
            const superMenu = self.contextMenuItems.bind(self)
            const superTrackMenu = self.trackMenuItems.bind(self)
            const superHover = self.setFeatureIdUnderMouse.bind(self)
            const superContext = self.setContextMenuFeature.bind(self)
            return {
              actions: {
                // Only the thread id leaves for React; bins and "pointer left" both mean no preview.
                setFeatureIdUnderMouse(id?: string) {
                  superHover(id)
                  if (!isMarkerTrack(self)) return
                  const parsed = id === undefined ? undefined : parseMarkerId(id)
                  getBridge()?.hover(parsed?.kind === 'thread' ? parsed.threadId : undefined)
                },
                // A closed or emptied menu must not leave a click point for the next one.
                setContextMenuFeature(feature: Feature | undefined) {
                  superContext(feature)
                  if (feature === undefined) getBridge()?.clearContextPoint()
                },
                selectFeature(feature: Feature) {
                  if (isMarkerTrack(self)) openMarker(self, feature, getBridge())
                  else superSelect(feature)
                },
              },
              views: {
                // JBrowse's "Show tooltips" would turn its HTML tooltips back on for the markers.
                trackMenuItems(): MenuItem[] {
                  const items = superTrackMenu()
                  if (!isMarkerTrack(self)) return items
                  return items.map((item) =>
                    'subMenu' in item
                      ? {
                          ...item,
                          subMenu: item.subMenu.filter((sub) => !('label' in sub && sub.label === 'Show tooltips')),
                        }
                      : item,
                  )
                },
                contextMenuItems(): MenuItem[] {
                  const feature = self.contextMenuFeature
                  if (!isMarkerTrack(self)) {
                    return feature ? [...superMenu(), ...commentItems(self, feature, getBridge())] : superMenu()
                  }
                  if (!feature) return []
                  return [
                    {
                      label: feature.get('kind') === 'bin' ? 'Zoom to bin' : 'Open thread',
                      onClick: () => {
                        openMarker(self, feature, getBridge())
                      },
                    },
                  ]
                },
              },
            }
          }) as never
        }
        if (element instanceof ViewType && element.name === 'LinearGenomeView') {
          const type = element as unknown as {
            stateModel: { extend(init: (self: RubberBandViewModel) => object): unknown }
          }
          type.stateModel = type.stateModel.extend((self) => {
            const superItems = self.rubberBandMenuItems.bind(self)
            return {
              views: {
                // getSelectedRegions floors the start and ceils the end, one entry per sequence the selection touches.
                rubberBandMenuItems(): MenuItem[] {
                  const items = superItems()
                  const selected = self.getSelectedRegions(self.leftOffset, self.rightOffset)
                  const [only] = selected
                  const one = selected.length === 1
                  return [
                    ...items,
                    {
                      label: 'Comment on this range',
                      disabled: !one,
                      ...(!one && { subLabel: 'Select within one sequence' }),
                      onClick: () => {
                        if (one) {
                          getBridge()?.startDraft({
                            kind: 'range',
                            region: { refName: only.refName, start: only.start, end: only.end },
                          })
                        }
                      },
                    },
                  ]
                },
              },
            }
          }) as never
        }
        return element
      })
    }
  }

  return {
    plugin: CommentsPlugin,
    setBridge(bridge) {
      current = bridge
    },
  }
}
