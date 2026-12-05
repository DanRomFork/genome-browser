import type { IncomingMessage, ServerResponse } from 'node:http'
import type { Plugin } from 'vite'

interface Marker {
  id: string
  refName: string
  start: number
  end: number
  label: string
}

type Next = (err?: unknown) => void
type Middleware = (req: IncomingMessage, res: ServerResponse, next: Next) => void

export function spikeApi(): Plugin {
  const markers: Marker[] = [{ id: 'm1', refName: 'ctgA', start: 300, end: 350, label: 'seed' }]
  let nextId = 2

  const send = (res: ServerResponse, status: number, body: unknown) => {
    res.statusCode = status
    res.setHeader('Content-Type', 'application/json')
    res.end(JSON.stringify(body))
  }

  const middleware: Middleware = (req, res, next) => {
    const url = new URL(req.url ?? '/', 'http://localhost')
    if (url.pathname !== '/spike-api/features') return next()

    if (req.method === 'GET') {
      const refName = url.searchParams.get('refName')
      const qStart = Number(url.searchParams.get('start') ?? '-Infinity')
      const qEnd = Number(url.searchParams.get('end') ?? 'Infinity')
      return send(
        res,
        200,
        markers.filter((m) => (!refName || m.refName === refName) && m.start < qEnd && m.end > qStart),
      )
    }

    if (req.method === 'POST') {
      let raw = ''
      req.on('data', (c) => (raw += c))
      req.on('end', () => {
        try {
          const b = JSON.parse(raw) as Partial<Marker>
          if (typeof b.refName !== 'string' || typeof b.label !== 'string' || !Number.isFinite(b.start) || !Number.isFinite(b.end)) {
            return send(res, 400, { error: 'refName, start, end, label required' })
          }
          const m: Marker = { id: `m${nextId++}`, refName: b.refName, start: b.start!, end: b.end!, label: b.label }
          markers.push(m)
          send(res, 201, m)
        } catch {
          send(res, 400, { error: 'invalid JSON' })
        }
      })
      return
    }

    send(res, 405, { error: 'method not allowed' })
  }

  return {
    name: 'spike-api',
    configureServer(server) {
      server.middlewares.use(middleware)
    },
    configurePreviewServer(server) {
      server.middlewares.use(middleware)
    },
  }
}
