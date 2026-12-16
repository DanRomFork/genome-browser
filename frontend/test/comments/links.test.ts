import { describe, expect, it } from 'vitest'
import { safeHref } from '../../src/comments/links'

describe('safeHref accepts http, https and mailto', () => {
  const accepted: [string, string][] = [
    ['http://example.com', 'http://example.com/'],
    ['https://example.com', 'https://example.com/'],
    ['https://example.com/a/b', 'https://example.com/a/b'],
    ['HTTPS://Example.COM/Path', 'https://example.com/Path'],
    ['HtTp://example.com', 'http://example.com/'],
    ['https://example.com:8443/x', 'https://example.com:8443/x'],
    ['https://example.com:443/x', 'https://example.com/x'],
    ['http://example.com?q=1&r=2', 'http://example.com/?q=1&r=2'],
    ['https://example.com/p?q=a b#frag', 'https://example.com/p?q=a%20b#frag'],
    ['https://example.com/p#section-2', 'https://example.com/p#section-2'],
    ['http://user:pw@Host.com:8080/x', 'http://user:pw@host.com:8080/x'],
    ['https://bücher.de/ä', 'https://xn--bcher-kva.de/%C3%A4'],
    ['http://127.0.0.1:3000/', 'http://127.0.0.1:3000/'],
    ['http://[::1]:8080/', 'http://[::1]:8080/'],
    ['mailto:a@b.com', 'mailto:a@b.com'],
    ['MAILTO:a@b.com', 'mailto:a@b.com'],
    ['mailto:A@B.com?subject=x y', 'mailto:A@B.com?subject=x%20y'],
    ['  https://example.com  ', 'https://example.com/'],
    ['https://example.com/\ta', 'https://example.com/a'],
  ]
  it.each(accepted)('%j -> %j', (input, href) => {
    expect(safeHref(input)).toBe(href)
  })

  it('accepts a very long URL unchanged', () => {
    const url = 'https://example.com/' + 'a'.repeat(100_000)
    expect(safeHref(url)).toBe(url)
  })
})

describe('safeHref rejects everything else', () => {
  const rejected: string[] = [
    // javascript in all its disguises
    'javascript:alert(1)',
    'JavaScript:alert(1)',
    'JAVASCRIPT:alert(1)',
    '  javascript:alert(1)',
    '\tjavascript:alert(1)',
    '\n javascript:alert(1)',
    'java\tscript:alert(1)',
    'java\nscript:alert(1)',
    'java\rscript:alert(1)',
    '\u0000javascript:alert(1)',
    '\u0001javascript:alert(1)',
    '\u001fjavascript:alert(1)',
    ' \u0000 javascript:alert(1)',
    'javascript&#58;alert(1)',
    'javascript&colon;alert(1)',
    'jav&#x09;ascript:alert(1)',
    '&#106;avascript:alert(1)',
    'javascript%3Aalert(1)',
    'javascript://%0Aalert(1)',
    'javascript://example.com/%0Aalert(1)',
    '​javascript:alert(1)',
    'javascripıt:alert(1)',
    'ｊavascript:alert(1)',
    'vbscript:msgbox(1)',
    // other schemes
    'data:text/html,<script>alert(1)</script>',
    'data:text/html;base64,PHNjcmlwdD5hbGVydCgxKTwvc2NyaXB0Pg==',
    'data:image/svg+xml,<svg onload=alert(1)>',
    'file:///etc/passwd',
    'ftp://example.com/x',
    'blob:https://example.com/uuid',
    'about:blank',
    'chrome://settings',
    'tel:+441234567890',
    'sms:+441234567890',
    'ws://example.com',
    'wss://example.com',
    // relative and non-absolute
    '/t/1',
    't/1',
    './x',
    '../x',
    '#frag',
    '?q=1',
    '//evil.com',
    '//evil.com/path',
    'example.com',
    'www.example.com/x',
    '',
    ' ',
    ' \t\n ',
    // invalid
    'http:',
    'https:',
    'http://',
    'https://',
    'http://exa mple.com',
    'https://exa mple.com',
    'http://[::1',
    '\\\\evil.com',
    '\\evil.com',
    'ｈttps://example.com',
    ':',
    'mailto',
  ]
  it.each(rejected)('%j is rejected', (input) => {
    expect(safeHref(input)).toBeUndefined()
  })

  it('rejects a very long non-allowed URL', () => {
    expect(safeHref('javascript:' + 'a'.repeat(100_000))).toBeUndefined()
    expect(safeHref('/' + 'a'.repeat(100_000))).toBeUndefined()
  })
})

describe('safeHref on inputs the URL parser normalises into an allowed scheme', () => {
  // Recorded behaviour of new URL: special schemes tolerate missing or wrong slashes. Whatever the
  // result, it must be undefined or a plain https href to evil.com, never another host or scheme.
  it.each(['https:evil.com', 'https:\\\\evil.com', 'https:/evil.com', 'https:///evil.com', 'https:\\evil.com'])(
    '%j is undefined or an https href to evil.com',
    (input) => {
      const href = safeHref(input)
      if (href !== undefined) expect(href).toBe('https://evil.com/')
    },
  )

  it.each(['http:/evil.com', 'http:///evil.com', 'http:evil.com'])(
    '%j is undefined or an http href to evil.com',
    (input) => {
      const href = safeHref(input)
      if (href !== undefined) expect(href).toBe('http://evil.com/')
    },
  )

  it('never returns a non-allowed scheme for any input', () => {
    const inputs = ['java\tscript:alert(1)', '\u0000javascript:x', 'data:text/html,x', 'JaVaScRiPt:1', ' vbscript:x']
    for (const input of inputs) {
      const href = safeHref(input)
      if (href !== undefined) expect(href).toMatch(/^(https?:|mailto:)/)
    }
  })
})

describe('markdown packages', () => {
  it.each(['react-markdown', 'remark-gfm', 'remark-breaks'])('%s imports', async (name) => {
    const mod = (await import(/* @vite-ignore */ name)) as { default?: unknown }
    expect(mod.default).toBeTypeOf('function')
  })
})
