import { describe, expect, it, vi } from 'vitest'
import { httpCommentsApi, type NewThreadInput } from '../../src/api/comments'
import { createApiClient } from '../../src/api/client'
import { ApiFailure } from '../../src/api/errors'

const BASE = 'http://localhost/api/v1'
const TH = '11111111-1111-4111-8111-111111111111'
const CM = '22222222-2222-4222-8222-222222222222'

const author = { display_name: 'Ann' }
const comment = {
  id: CM,
  status: 'visible',
  body: 'hello',
  author,
  revision: 1,
  created_at: '2026-12-06T10:00:00Z',
  mine: true,
}
const thread = {
  id: TH,
  assembly: 'GCF_000000001.1',
  sequence: 'NC_000001.1',
  start: 100,
  end: 200,
  comment_count: 1,
  created_at: '2026-12-06T10:00:00Z',
  last_activity_at: '2026-12-06T10:00:00Z',
  comments: [comment],
}
const markers = {
  threads: [
    {
      id: TH,
      sequence: 'NC_000001.1',
      start: 100,
      end: 200,
      comment_count: 1,
      created_at: '2026-12-06T10:00:00Z',
      last_activity_at: '2026-12-06T10:00:00Z',
      preview: 'hello',
      author,
    },
  ],
  bins: [],
}

const json = (body: unknown, status = 200, headers: Record<string, string> = {}): Response =>
  new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json', ...headers } })

function setup(respond: (request: Request) => Response | Promise<Response>) {
  const stub = vi.fn((request: Request) =>
    request.signal.aborted ? Promise.reject(request.signal.reason as Error) : Promise.resolve(respond(request)),
  )
  const comments = httpCommentsApi(createApiClient({ fetch: stub as unknown as typeof fetch, baseUrl: BASE }))
  return { stub, comments }
}

async function sent(stub: ReturnType<typeof setup>['stub']) {
  const call = stub.mock.calls.at(-1)
  if (!call) throw new Error('fetch was not called')
  const request = call[0]
  const text = await request.clone().text()
  const url = new URL(request.url)
  return {
    method: request.method,
    path: url.pathname,
    search: url.search,
    query: Object.fromEntries(url.searchParams),
    body: text === '' ? undefined : (JSON.parse(text) as unknown),
    signal: request.signal,
  }
}

const live = () => new AbortController().signal

describe('getMarkers', () => {
  it('GET with seq, start and end as query parameters and the accession in the path', async () => {
    const { comments, stub } = setup(() => json(markers))
    await expect(comments.getMarkers('GCF_000000001.1', 'NC_000001.1', 100, 5000, live())).resolves.toEqual(markers)
    expect(await sent(stub)).toMatchObject({
      method: 'GET',
      path: '/api/v1/assemblies/GCF_000000001.1/markers',
      query: { seq: 'NC_000001.1', start: '100', end: '5000' },
      body: undefined,
    })
  })

  it('encodes the path parameter and the sequence name', async () => {
    const { comments, stub } = setup(() => json({ threads: [], bins: [] }))
    await comments.getMarkers('a/b c', 'chr 1&x=y#z', 0, 1)
    const r = await sent(stub)
    expect(r.path).toBe('/api/v1/assemblies/a%2Fb%20c/markers')
    expect(r.query.seq).toBe('chr 1&x=y#z')
    expect(Object.keys(r.query).sort()).toEqual(['end', 'seq', 'start'])
  })

  it('sends zero and large coordinates as plain integers', async () => {
    const { comments, stub } = setup(() => json({ threads: [], bins: [] }))
    await comments.getMarkers('GCF_000000001.1', 's', 0, 249_250_621)
    expect((await sent(stub)).query).toEqual({ seq: 's', start: '0', end: '249250621' })
  })

  it('returns bins when the server answers with bins', async () => {
    const bins = { threads: [], bins: [{ start: 0, end: 1000, count: 600 }] }
    const { comments } = setup(() => json(bins))
    await expect(comments.getMarkers('GCF_000000001.1', 's', 0, 1000)).resolves.toEqual(bins)
  })

  it('passes the signal when given, and works without one', async () => {
    const { comments, stub } = setup(() => json(markers))
    const c = new AbortController()
    await comments.getMarkers('GCF_000000001.1', 's', 0, 10, c.signal)
    c.abort()
    expect((await sent(stub)).signal.aborted).toBe(true)
    await expect(comments.getMarkers('GCF_000000001.1', 's', 0, 10)).resolves.toEqual(markers)
  })

  it('an aborted request rejects with the abort, not an ApiFailure', async () => {
    const { comments } = setup(() => json(markers))
    const c = new AbortController()
    c.abort()
    const failure: unknown = await comments.getMarkers('GCF_000000001.1', 's', 0, 10, c.signal).catch((e: unknown) => e)
    expect(failure).not.toBeInstanceOf(ApiFailure)
  })
})

describe('getThread', () => {
  it('GET /threads/{id} with the signal', async () => {
    const { comments, stub } = setup(() => json(thread))
    const c = new AbortController()
    await expect(comments.getThread(TH, c.signal)).resolves.toEqual(thread)
    const r = await sent(stub)
    expect(r).toMatchObject({ method: 'GET', path: `/api/v1/threads/${TH}`, search: '', body: undefined })
    c.abort()
    expect(r.signal.aborted).toBe(true)
  })

  it('encodes the id as one path segment', async () => {
    const { comments, stub } = setup(() => json(thread))
    await comments.getThread('a/b?c#d', live())
    expect((await sent(stub)).path).toBe('/api/v1/threads/a%2Fb%3Fc%23d')
  })

  it('a placeholder comment (deleted, no body) is returned as is', async () => {
    const t = {
      ...thread,
      comments: [{ id: CM, status: 'deleted', created_at: '2026-12-06T10:00:00Z', mine: false }, comment],
    }
    const { comments } = setup(() => json(t))
    await expect(comments.getThread(TH, live())).resolves.toEqual(t)
  })
})

describe('createThread', () => {
  const base: NewThreadInput = {
    assembly: 'GCF_000000001.1',
    sequence: 'NC_000001.1',
    start: 100,
    end: 200,
    body: 'a **bold** claim',
  }

  it('PUT /threads/{id} with the client id in the path and the exact body fields', async () => {
    const { comments, stub } = setup(() => json(thread, 201))
    await expect(comments.createThread(TH, base)).resolves.toEqual(thread)
    expect(await sent(stub)).toMatchObject({
      method: 'PUT',
      path: `/api/v1/threads/${TH}`,
      body: { assembly: 'GCF_000000001.1', sequence: 'NC_000001.1', start: 100, end: 200, body: 'a **bold** claim' },
    })
  })

  it('omits feature_context when absent (the key does not exist at all)', async () => {
    const { comments, stub } = setup(() => json(thread, 201))
    await comments.createThread(TH, base)
    const { body } = await sent(stub)
    expect(Object.keys(body as object).sort()).toEqual(['assembly', 'body', 'end', 'sequence', 'start'])
  })

  it('maps featureContext to snake_case feature_context', async () => {
    const { comments, stub } = setup(() => json(thread, 201))
    await comments.createThread(TH, {
      ...base,
      featureContext: { annotationSetId: 'ncbi-refseq-e2e', featureId: 'rna-XM_900001.1', part: 'exon' },
    })
    const { body } = (await sent(stub)) as { body: Record<string, unknown> }
    expect(body.feature_context).toEqual({
      annotation_set_id: 'ncbi-refseq-e2e',
      feature_id: 'rna-XM_900001.1',
      part: 'exon',
    })
    expect(Object.keys(body).sort()).toEqual(['assembly', 'body', 'end', 'feature_context', 'sequence', 'start'])
    expect(Object.keys(body)).not.toContain('featureContext')
  })

  it.each(['gene', 'transcript', 'exon', 'intron'] as const)('sends part %s unchanged', async (part) => {
    const { comments, stub } = setup(() => json(thread, 201))
    await comments.createThread(TH, { ...base, featureContext: { annotationSetId: 's', featureId: 'f', part } })
    const { body } = (await sent(stub)) as { body: { feature_context: { part: string } } }
    expect(body.feature_context.part).toBe(part)
  })

  it('sends the body text untouched (newlines, unicode, markdown)', async () => {
    const text = 'line 1\n\nline 2 é \u{1F600} `code` <b>x</b>'
    const { comments, stub } = setup(() => json(thread, 201))
    await comments.createThread(TH, { ...base, body: text })
    expect(((await sent(stub)).body as { body: string }).body).toBe(text)
  })

  it.each([200, 201])('a %i answer resolves with the thread (a repeated request is 200)', async (status) => {
    const { comments } = setup(() => json(thread, status))
    await expect(comments.createThread(TH, base)).resolves.toEqual(thread)
  })

  it('takes no signal: a write is not cancelled by unmounting', async () => {
    const { comments, stub } = setup(() => json(thread, 201))
    await comments.createThread(TH, base)
    expect((await sent(stub)).signal.aborted).toBe(false)
  })
})

describe('reply', () => {
  it('PUT /threads/{id}/comments/{cid} with only the body', async () => {
    const { comments, stub } = setup(() => json(comment, 201))
    await expect(comments.reply(TH, CM, 'a reply')).resolves.toEqual(comment)
    expect(await sent(stub)).toMatchObject({
      method: 'PUT',
      path: `/api/v1/threads/${TH}/comments/${CM}`,
      body: { body: 'a reply' },
    })
    expect(Object.keys((await sent(stub)).body as object)).toEqual(['body'])
  })

  it('encodes both path parameters', async () => {
    const { comments, stub } = setup(() => json(comment, 201))
    await comments.reply('a/b', 'c d', 'x')
    expect((await sent(stub)).path).toBe('/api/v1/threads/a%2Fb/comments/c%20d')
  })

  it.each([200, 201])('a %i answer resolves with the comment', async (status) => {
    const { comments } = setup(() => json(comment, status))
    await expect(comments.reply(TH, CM, 'x')).resolves.toEqual(comment)
  })
})

describe('deleteComment', () => {
  it('DELETE /comments/{cid}, no body, 204 resolves', async () => {
    const { comments, stub } = setup(() => new Response(null, { status: 204 }))
    await expect(comments.deleteComment(CM)).resolves.toBeUndefined()
    expect(await sent(stub)).toMatchObject({ method: 'DELETE', path: `/api/v1/comments/${CM}`, body: undefined })
  })

  it('encodes the id', async () => {
    const { comments, stub } = setup(() => new Response(null, { status: 204 }))
    await comments.deleteComment('a/b')
    expect((await sent(stub)).path).toBe('/api/v1/comments/a%2Fb')
  })
})

describe('listThreads', () => {
  const page = { threads: markers.threads, next_cursor: 'abc' }

  it('GET /assemblies/{asm}/threads with no query on the first page, and the page as sent', async () => {
    const { comments, stub } = setup(() => json(page))
    await expect(comments.listThreads('GCF_000000001.1', {}, live())).resolves.toEqual(page)
    expect(await sent(stub)).toMatchObject({
      method: 'GET',
      path: '/api/v1/assemblies/GCF_000000001.1/threads',
      search: '',
      body: undefined,
    })
  })

  it('sends the cursor encoded as one query value', async () => {
    const { comments, stub } = setup(() => json({ threads: [] }))
    await comments.listThreads('GCF_000000001.1', { cursor: 'a b&c=d/+=' }, live())
    const r = await sent(stub)
    expect(r.query).toEqual({ cursor: 'a b&c=d/+=' })
    expect(r.search).not.toContain('&c=d')
  })

  it('encodes the accession as one path segment', async () => {
    const { comments, stub } = setup(() => json({ threads: [] }))
    await comments.listThreads('a/b c', {}, live())
    expect((await sent(stub)).path).toBe('/api/v1/assemblies/a%2Fb%20c/threads')
  })

  it('a last page has no next_cursor key', async () => {
    const { comments } = setup(() => json({ threads: markers.threads }))
    const result = await comments.listThreads('GCF_000000001.1', {}, live())
    expect('next_cursor' in result).toBe(false)
  })

  it('passes the signal on', async () => {
    const { comments, stub } = setup(() => json(page))
    const c = new AbortController()
    await comments.listThreads('GCF_000000001.1', {}, c.signal)
    c.abort()
    expect((await sent(stub)).signal.aborted).toBe(true)
  })

  it('an aborted request rejects with the abort, not an ApiFailure', async () => {
    const { comments } = setup(() => json(page))
    const c = new AbortController()
    c.abort()
    const failure: unknown = await comments.listThreads('GCF_000000001.1', {}, c.signal).catch((e: unknown) => e)
    expect(failure).not.toBeInstanceOf(ApiFailure)
  })
})

describe('editComment', () => {
  const edited = { ...comment, body: 'edited', revision: 2, edited_at: '2026-12-06T11:00:00Z' }

  it('PATCH /comments/{cid} with exactly body and expected_revision (snake case), resolves with the comment', async () => {
    const { comments, stub } = setup(() => json(edited))
    await expect(comments.editComment(CM, 'edited', 1)).resolves.toEqual(edited)
    const r = await sent(stub)
    expect(r).toMatchObject({
      method: 'PATCH',
      path: `/api/v1/comments/${CM}`,
      search: '',
      body: { body: 'edited', expected_revision: 1 },
    })
    expect(Object.keys(r.body as object).sort()).toEqual(['body', 'expected_revision'])
  })

  it('sends a JSON content type and the same credentials mode as the other writes', async () => {
    const { comments, stub } = setup(() => json(edited))
    await comments.editComment(CM, 'edited', 1)
    await comments.reply(TH, CM, 'x')
    const patch = stub.mock.calls[0][0]
    const put = stub.mock.calls[1][0]
    expect(patch.headers.get('Content-Type')).toContain('application/json')
    expect(patch.credentials).toBe(put.credentials)
    expect(patch.headers.get('Origin')).toBe(put.headers.get('Origin'))
  })

  it('encodes the id as one path segment', async () => {
    const { comments, stub } = setup(() => json(edited))
    await comments.editComment('a/b?c#d', 'x', 1)
    expect((await sent(stub)).path).toBe('/api/v1/comments/a%2Fb%3Fc%23d')
  })

  it('sends the body text untouched and expected_revision as a number', async () => {
    const text = 'line 1\n\nline 2 \u00e9 \u{1F600} `code` <b>x</b>'
    const { comments, stub } = setup(() => json(edited))
    await comments.editComment(CM, text, 7)
    expect((await sent(stub)).body).toEqual({ body: text, expected_revision: 7 })
  })

  it('a same-body re-save (200, unchanged comment) resolves with it as is', async () => {
    const { comments } = setup(() => json(comment))
    await expect(comments.editComment(CM, 'hello', 1)).resolves.toEqual(comment)
  })

  it('takes no signal: a write is not cancelled by unmounting', async () => {
    const { comments, stub } = setup(() => json(edited))
    await comments.editComment(CM, 'edited', 1)
    expect((await sent(stub)).signal.aborted).toBe(false)
  })
})

describe('listCommentRevisions', () => {
  const revisions = [
    { revision: 1, body: 'first', created_at: '2026-12-06T10:00:00Z' },
    { revision: 2, body: 'second', created_at: '2026-12-06T11:00:00Z' },
    { revision: 3, body: 'third', created_at: '2026-12-06T12:00:00Z' },
  ]

  it('GET /comments/{cid}/revisions with no body or query, unwrapping revisions', async () => {
    const { comments, stub } = setup(() => json({ revisions }))
    await expect(comments.listCommentRevisions(CM, live())).resolves.toEqual(revisions)
    expect(await sent(stub)).toMatchObject({
      method: 'GET',
      path: `/api/v1/comments/${CM}/revisions`,
      search: '',
      body: undefined,
    })
  })

  it('keeps the server order (oldest first, last is current)', async () => {
    const { comments } = setup(() => json({ revisions }))
    const result = await comments.listCommentRevisions(CM, live())
    expect(result.map((r) => r.revision)).toEqual([1, 2, 3])
  })

  it('a single revision is a one-element array', async () => {
    const { comments } = setup(() => json({ revisions: [revisions[0]] }))
    await expect(comments.listCommentRevisions(CM, live())).resolves.toEqual([revisions[0]])
  })

  it('encodes the id as one path segment', async () => {
    const { comments, stub } = setup(() => json({ revisions }))
    await comments.listCommentRevisions('a/b?c#d', live())
    expect((await sent(stub)).path).toBe('/api/v1/comments/a%2Fb%3Fc%23d/revisions')
  })

  it('passes the signal on', async () => {
    const { comments, stub } = setup(() => json({ revisions }))
    const c = new AbortController()
    await comments.listCommentRevisions(CM, c.signal)
    c.abort()
    expect((await sent(stub)).signal.aborted).toBe(true)
  })

  it('an aborted request rejects with the abort, not an ApiFailure', async () => {
    const { comments } = setup(() => json({ revisions }))
    const c = new AbortController()
    c.abort()
    const failure: unknown = await comments.listCommentRevisions(CM, c.signal).catch((e: unknown) => e)
    expect(failure).not.toBeInstanceOf(ApiFailure)
  })
})

describe('failures', () => {
  const apiError = (code: string, message: string) => ({ error: { code, message } })
  const CODES: Record<number, string> = {
    400: 'invalid_request',
    401: 'unauthenticated',
    403: 'forbidden',
    404: 'not_found',
    409: 'conflict',
    410: 'gone',
    429: 'rate_limited',
    503: 'unavailable',
  }

  type Comments = ReturnType<typeof setup>['comments']
  // The statuses each operation documents in openapi.yaml.
  const operations: [string, (c: Comments) => Promise<unknown>, number[]][] = [
    ['getMarkers', (c) => c.getMarkers('GCF_000000001.1', 's', 0, 10, live()), [400, 404]],
    ['getThread', (c) => c.getThread(TH, live()), [404, 410]],
    ['listThreads', (c) => c.listThreads('GCF_000000001.1', { cursor: 'x' }, live()), [400, 404, 503]],
    [
      'createThread',
      (c) => c.createThread(TH, { assembly: 'a', sequence: 's', start: 0, end: 1, body: 'x' }),
      [400, 401, 403, 409, 410, 429, 503],
    ],
    ['reply', (c) => c.reply(TH, CM, 'x'), [400, 401, 403, 404, 409, 410, 429]],
    ['deleteComment', (c) => c.deleteComment(CM), [401, 403, 404]],
    ['editComment', (c) => c.editComment(CM, 'x', 1), [400, 401, 403, 404, 409, 410]],
    ['listCommentRevisions', (c) => c.listCommentRevisions(CM, live()), [404, 410]],
  ]

  for (const [name, call, statuses] of operations) {
    it.each(statuses)(`${name}: %i keeps status, code and the server's message`, async (status) => {
      const code = CODES[status] ?? ''
      const { comments } = setup(() => json(apiError(code, `message ${code}`), status))
      const failure = (await call(comments).catch((e: unknown) => e)) as ApiFailure
      expect(failure).toBeInstanceOf(ApiFailure)
      expect({ status: failure.status, code: failure.code, message: failure.message }).toEqual({
        status,
        code,
        message: `message ${code}`,
      })
    })

    it(`${name}: a network failure is status 0`, async () => {
      const comments = httpCommentsApi(
        createApiClient({
          fetch: (() => Promise.reject(new TypeError('Failed to fetch'))) as unknown as typeof fetch,
          baseUrl: BASE,
        }),
      )
      const failure = (await call(comments).catch((e: unknown) => e)) as ApiFailure
      expect(failure).toBeInstanceOf(ApiFailure)
      expect(failure.status).toBe(0)
    })

    it(`${name}: a non-JSON error body (nginx 502) keeps the status with a generic message`, async () => {
      const { comments } = setup(() => new Response('<html>Bad Gateway</html>', { status: 502 }))
      const failure = (await call(comments).catch((e: unknown) => e)) as ApiFailure
      expect(failure).toBeInstanceOf(ApiFailure)
      expect({ status: failure.status, code: failure.code, message: failure.message }).toEqual({
        status: 502,
        code: undefined,
        message: 'HTTP 502',
      })
    })
  }

  it('a 429 with Retry-After carries retryAfter', async () => {
    const { comments } = setup(() => json(apiError('rate_limited', 'Slow down'), 429, { 'Retry-After': '12' }))
    const failure = (await comments.reply(TH, CM, 'x').catch((e: unknown) => e)) as ApiFailure
    expect(failure.status).toBe(429)
    expect(failure.retryAfter).toBe(12)
  })

  it('a 200 with an empty body is a failure (status 0), not a silent success', async () => {
    const { comments } = setup(() => new Response('', { status: 200 }))
    const failure = (await comments.getThread(TH, live()).catch((e: unknown) => e)) as ApiFailure
    expect(failure).toBeInstanceOf(ApiFailure)
  })
})
