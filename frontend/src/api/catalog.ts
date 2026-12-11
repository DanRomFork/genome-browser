import type { ApiClient } from './client'
import { send } from './send'
import type { components } from './schema'

export type Assembly = components['schemas']['Assembly']
export type JBrowseConfig = components['schemas']['JBrowseConfig']

export interface CatalogApi {
  listAssemblies(signal: AbortSignal): Promise<Assembly[]>
  getJBrowseConfig(accession: string, signal: AbortSignal): Promise<JBrowseConfig>
}

export function httpCatalogApi(client: ApiClient): CatalogApi {
  return {
    async listAssemblies(signal) {
      const data = await send(signal, () => client.GET('/assemblies', { signal }))
      return data.assemblies
    },
    getJBrowseConfig(accession, signal) {
      return send(signal, () =>
        client.GET('/assemblies/{asm}/jbrowse-config', { params: { path: { asm: accession } }, signal }),
      )
    },
  }
}
