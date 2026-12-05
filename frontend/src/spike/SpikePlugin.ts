import Plugin from '@jbrowse/core/Plugin'
import type PluginManager from '@jbrowse/core/PluginManager'
import { AdapterType, DisplayType, ViewType, WidgetType } from '@jbrowse/core/pluggableElementTypes'
import { SpikeMarkerAdapter, spikeMarkerConfigSchema } from './SpikeMarkerAdapter.ts'
import { spikeFeatureMenuItem, spikeRangeMenuItem } from './menus.ts'
import { SpikeWidget, spikeWidgetConfigSchema, spikeWidgetStateModel } from './SpikeWidget.tsx'

export default class SpikePlugin extends Plugin {
  name = 'SpikePlugin'

  install(pm: PluginManager) {
    pm.addAdapterType(
      () =>
        new AdapterType({
          name: 'SpikeMarkerAdapter',
          configSchema: spikeMarkerConfigSchema,
          AdapterClass: SpikeMarkerAdapter,
        }),
    )

    pm.addWidgetType(
      () =>
        new WidgetType({
          name: 'SpikeThreadWidget',
          heading: 'Spike thread',
          configSchema: spikeWidgetConfigSchema,
          stateModel: spikeWidgetStateModel,
          ReactComponent: SpikeWidget,
        }),
    )

    pm.addToExtensionPoint('Core-extendPluggableElement', (el: unknown) => {
      if (el instanceof ViewType && el.name === 'LinearGenomeView') {
        // eslint-disable-next-line @typescript-eslint/no-explicit-any
        el.stateModel = (el.stateModel as any).extend((self: any) => {
          const superItems = self.rubberBandMenuItems
          return {
            views: {
              rubberBandMenuItems() {
                return [...superItems(), spikeRangeMenuItem(self)]
              },
            },
          }
        })
      }
      return el
    })

    pm.addToExtensionPoint('Core-extendPluggableElement', (el: unknown) => {
      if (el instanceof DisplayType && el.name === 'LinearBasicDisplay') {
        // eslint-disable-next-line @typescript-eslint/no-explicit-any
        el.stateModel = (el.stateModel as any).extend((self: any) => {
          const superItems = self.contextMenuItems
          return {
            views: {
              contextMenuItems() {
                return [...superItems(), ...spikeFeatureMenuItem(self)]
              },
            },
          }
        })
      }
      return el
    })
  }
}
