import type { ApiClient } from './client'
import { failureFromRejection, failureFromResponse } from './errors'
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

interface Result {
  data?: unknown
  error?: unknown
  response: Response
}

/** Only a rejected request goes through failureFromRejection; an HTTP error keeps its status and code. */
async function send<R extends Result>(signal: AbortSignal, request: () => Promise<R>): Promise<NonNullable<R['data']>> {
  let result: R
  try {
    result = await request()
  } catch (e) {
    throw failureFromRejection(e, signal)
  }
  if (result.data !== undefined && result.data !== null) return result.data
  throw failureFromResponse(result.response, result.error)
}
