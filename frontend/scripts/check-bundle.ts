import { readFileSync } from 'node:fs'
import { join } from 'node:path'
import { gzipSync } from 'node:zlib'

const LIMIT_KIB = 120
const dist = join(import.meta.dirname, '..', 'dist')
const html = readFileSync(join(dist, 'index.html'), 'utf8')

// What the browser fetches before the app can start: the entry script, every modulepreload and
// stylesheet. Attributes are read independently of their order.
const attr = (tag: string, name: string) => new RegExp(String.raw`\s${name}="([^"]*)"`).exec(tag)?.[1]
const entries = [...html.matchAll(/<script\s[^>]*>/g)].flatMap((m) => attr(m[0], 'src') ?? [])
const links = [...html.matchAll(/<link\s[^>]*>/g)].flatMap((m) => {
  const rel = attr(m[0], 'rel')
  const href = attr(m[0], 'href')
  return href && (rel === 'modulepreload' || rel === 'stylesheet') ? [href] : []
})
if (entries.length === 0) {
  console.error('No entry script found in dist/index.html.')
  process.exit(1)
}
const urls = [...entries, ...links]

let total = 0
for (const url of new Set(urls)) {
  const bytes = gzipSync(readFileSync(join(dist, url.replace(/^\//, '')))).length
  console.log(`${(bytes / 1024).toFixed(1).padStart(8)} KiB  ${url}`)
  total += bytes
}
const kib = total / 1024
console.log(`${kib.toFixed(1)} KiB gzip total (limit ${String(LIMIT_KIB)})`)
if (kib > LIMIT_KIB) {
  console.error('The shell is over its size limit.')
  process.exit(1)
}
