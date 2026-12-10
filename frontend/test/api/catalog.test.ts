import { describe, expect, it, vi } from 'vitest'
import { createApiClient } from '../../src/api/client'
import { httpCatalogApi } from '../../src/api/catalog'
import { ApiFailure } from '../../src/api/errors'
import type { components } from '../../src/api/schema'

type Assembly = components['schemas']['Assembly']
type JBrowseConfig = components['schemas']['JBrowseConfig']

const BASE = 'http://localhost/api/v1'

const assembly: Assembly = {
  accession: 'GCF_000000001.1',
  name: 'spike',
  source: 'NCBI RefSeq',
  organism: { scientific_name: 'Culex quinquefasciatus', taxon_id: 7176 },
  sequences: [{ name: 'NC_000001.1', length: 1000, aliases: ['1'] }],
  annotation_sets: [
    {
      id: 'ncbi-refseq-rs_2024_01',
      source: 'NCBI RefSeq',
      release: 'RS_2024_01',
      is_default: true,
      imported_at: '2026-01-01T00:00:00Z',
    },
  ],
}

const config: JBrowseConfig = {
  assembly: { name: 'GCF_000000001.1' },
  tracks: [{ trackId: 't1' }],
  text_search_adapters: [],
  default_track_ids: ['t1'],
}

const json = (body: unknown, status = 200): Response =>
  new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  })

function setup(respond: (request: Request) => Response | Promise<Response>) {
  // Like a real fetch: an already-aborted request rejects with the signal's reason.
  const stub = vi.fn((request: Request) =>
    request.signal.aborted ? Promise.reject(request.signal.reason as Error) : Promise.resolve(respond(request)),
  )
  const catalog = httpCatalogApi(createApiClient({ fetch: stub as unknown as typeof fetch, baseUrl: BASE }))
  return { stub, catalog }
}

function lastRequest(stub: ReturnType<typeof setup>['stub']): Request {
  const call = stub.mock.calls.at(-1)
  if (!call) throw new Error('fetch was not called')
  return call[0]
}

function expectFailure(failure: unknown, want: { status: number; code?: string; message: string }): void {
  expect(failure).toBeInstanceOf(ApiFailure)
  const f = failure as ApiFailure
  expect({ status: f.status, code: f.code, message: f.message }).toEqual({
    status: want.status,
    code: want.code,
    message: want.message,
  })
}

const live = () => new AbortController().signal

describe('httpCatalogApi.listAssemblies', () => {
  it('returns the assemblies array', async () => {
    const { catalog, stub } = setup(() => json({ assemblies: [assembly] }))
    await expect(catalog.listAssemblies(live())).resolves.toEqual([assembly])
    const request = lastRequest(stub)
    expect(request.method).toBe('GET')
    expect(request.url).toBe('http://localhost/api/v1/assemblies')
  })

  it('returns an empty list', async () => {
    const { catalog } = setup(() => json({ assemblies: [] }))
    await expect(catalog.listAssemblies(live())).resolves.toEqual([])
  })
})

describe('httpCatalogApi.getJBrowseConfig', () => {
  it('requests the exact URL with GET and parses the config', async () => {
    const { catalog, stub } = setup(() => json(config))
    await expect(catalog.getJBrowseConfig('GCF_000000001.1', live())).resolves.toEqual(config)
    const request = lastRequest(stub)
    expect(request.method).toBe('GET')
    expect(new URL(request.url).pathname).toBe('/api/v1/assemblies/GCF_000000001.1/jbrowse-config')
  })

  it('encodes the accession as one path segment', async () => {
    const { catalog, stub } = setup(() => json(config))
    await catalog.getJBrowseConfig('a/b c?d#e', live())
    const url = new URL(lastRequest(stub).url)
    expect(url.pathname).toBe('/api/v1/assemblies/a%2Fb%20c%3Fd%23e/jbrowse-config')
    expect(url.search).toBe('')
    expect(url.hash).toBe('')
  })
})

describe('failures', () => {
  const notFound = {
    error: { code: 'not_found', message: 'No assembly GCF_000000009.1' },
  }

  it('maps a 404 ApiError to code and server message', async () => {
    const { catalog } = setup(() => json(notFound, 404))
    const failure: unknown = await catalog.getJBrowseConfig('GCF_000000009.1', live()).catch((e: unknown) => e)
    expectFailure(failure, {
      status: 404,
      code: 'not_found',
      message: 'No assembly GCF_000000009.1',
    })
  })

  it('maps a 503 ApiError to unavailable', async () => {
    const { catalog } = setup(() => json({ error: { code: 'unavailable', message: 'Database down' } }, 503))
    const failure: unknown = await catalog.listAssemblies(live()).catch((e: unknown) => e)
    expectFailure(failure, { status: 503, code: 'unavailable', message: 'Database down' })
  })

  it('passes an unknown code string through', async () => {
    const { catalog } = setup(() => json({ error: { code: 'teapot', message: 'short' } }, 418))
    const failure: unknown = await catalog.listAssemblies(live()).catch((e: unknown) => e)
    expectFailure(failure, { status: 418, code: 'teapot', message: 'short' })
  })

  it('treats a 502 HTML body as status only', async () => {
    const { catalog } = setup(
      () =>
        new Response('<html>Bad Gateway</html>', {
          status: 502,
          headers: { 'Content-Type': 'text/html' },
        }),
    )
    const failure: unknown = await catalog.listAssemblies(live()).catch((e: unknown) => e)
    expectFailure(failure, { status: 502, message: 'HTTP 502' })
    expect((failure as ApiFailure).code).toBeUndefined()
  })

  it('fails on a 200 with no body', async () => {
    const { catalog } = setup(() => new Response(null, { status: 200 }))
    const failure: unknown = await catalog.listAssemblies(live()).catch((e: unknown) => e)
    expectFailure(failure, { status: 200, message: 'HTTP 200' })
  })

  it('fails with status 0 and a SyntaxError cause on a 200 HTML body', async () => {
    const { catalog } = setup(
      () => new Response('<!doctype html><html></html>', { status: 200, headers: { 'Content-Type': 'text/html' } }),
    )
    const failure: unknown = await catalog.listAssemblies(live()).catch((e: unknown) => e)
    expect(failure).toBeInstanceOf(ApiFailure)
    expect((failure as ApiFailure).status).toBe(0)
    expect((failure as ApiFailure).cause).toBeInstanceOf(SyntaxError)
  })

  it('wraps a network TypeError as status 0 with the cause', async () => {
    const cause = new TypeError('Failed to fetch')
    const stub = vi.fn(() => Promise.reject(cause))
    const catalog = httpCatalogApi(createApiClient({ fetch: stub, baseUrl: BASE }))
    const failure: unknown = await catalog.listAssemblies(live()).catch((e: unknown) => e)
    expectFailure(failure, { status: 0, message: 'Failed to fetch' })
    expect((failure as ApiFailure).code).toBeUndefined()
    expect((failure as ApiFailure).cause).toBe(cause)
  })
})

describe('abort', () => {
  it('rethrows an already-aborted signal as the abort error, not ApiFailure', async () => {
    const controller = new AbortController()
    controller.abort()
    const { catalog } = setup(() => json({ assemblies: [] }))
    const failure: unknown = await catalog.listAssemblies(controller.signal).catch((e: unknown) => e)
    expect(failure).not.toBeInstanceOf(ApiFailure)
    expect(failure).toBeInstanceOf(Error)
    expect((failure as Error).name).toBe('AbortError')
  })

  it('rethrows an abort during the request as the abort error', async () => {
    const controller = new AbortController()
    const { catalog, stub } = setup(
      (request) =>
        new Promise<Response>((_resolve, reject) => {
          request.signal.addEventListener('abort', () => {
            reject(request.signal.reason as Error)
          })
        }),
    )
    const pending = catalog.getJBrowseConfig('GCF_000000001.1', controller.signal)
    const outcome = pending.catch((e: unknown) => e)
    await vi.waitFor(() => {
      expect(stub).toHaveBeenCalled()
    })
    controller.abort()
    const failure = await outcome
    expect(failure).not.toBeInstanceOf(ApiFailure)
    expect((failure as Error).name).toBe('AbortError')
  })

  it.each([
    ['an Error', new Error('stop')],
    ['a string', 'x'],
  ])('rethrows the exact custom abort reason (%s)', async (_label, reason) => {
    const controller = new AbortController()
    controller.abort(reason)
    const { catalog } = setup(() => json({ assemblies: [] }))
    const failure: unknown = await catalog.listAssemblies(controller.signal).catch((e: unknown) => e)
    expect(failure).toBe(reason)
  })

  it('wraps a real network error that follows an abort with a different reason', async () => {
    const controller = new AbortController()
    const cause = new TypeError('Failed to fetch')
    const stub = vi.fn(() => {
      controller.abort(new Error('stop'))
      return Promise.reject(cause)
    })
    const catalog = httpCatalogApi(createApiClient({ fetch: stub, baseUrl: BASE }))
    const failure: unknown = await catalog.listAssemblies(controller.signal).catch((e: unknown) => e)
    expectFailure(failure, { status: 0, message: 'Failed to fetch' })
    expect((failure as ApiFailure).cause).toBe(cause)
  })

  it('forwards the signal to fetch', async () => {
    const controller = new AbortController()
    const { catalog, stub } = setup(() => json({ assemblies: [] }))
    await catalog.listAssemblies(controller.signal)
    const { signal } = lastRequest(stub)
    expect(signal.aborted).toBe(false)
    controller.abort()
    expect(signal.aborted).toBe(true)
  })
})
