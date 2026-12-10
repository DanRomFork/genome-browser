import createClient, { type Client } from 'openapi-fetch'
import type { paths } from './schema'

export type ApiClient = Client<paths>

export interface ApiClientOptions {
  /** Defaults to the global fetch. */
  fetch?: typeof globalThis.fetch
  /** Defaults to the same-origin '/api/v1'. Tests outside a browser pass an absolute URL: Node's Request rejects relative ones. */
  baseUrl?: string
}

export function createApiClient({ fetch, baseUrl = '/api/v1' }: ApiClientOptions = {}): ApiClient {
  return createClient<paths>({ baseUrl, ...(fetch ? { fetch } : {}) })
}
