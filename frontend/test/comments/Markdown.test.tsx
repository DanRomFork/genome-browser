// @vitest-environment jsdom
import { render } from '@testing-library/react'
import { describe, expect, it } from 'vitest'
import { Markdown } from '../../src/comments/Markdown'

function html(text: string): HTMLElement {
  const { container } = render(<Markdown text={text} />)
  return container
}

const EXACT_REL = 'nofollow noopener noreferrer ugc'
const FORBIDDEN = 'script, iframe, style, svg, img, h1, h2, h3, h4, h5, h6, form, object, embed, link, meta'

function expectNoActiveAttributes(root: HTMLElement) {
  for (const el of root.querySelectorAll('*')) {
    expect(el.hasAttribute('style'), el.outerHTML).toBe(false)
    for (const name of el.getAttributeNames()) expect(name.startsWith('on'), el.outerHTML).toBe(false)
  }
}

describe('Markdown: structure', () => {
  it('turns a single newline inside a paragraph into a <br>', () => {
    const c = html('line one\nline two\nline three')
    expect(c.querySelectorAll('p')).toHaveLength(1)
    expect(c.querySelectorAll('br')).toHaveLength(2)
    expect(c.textContent).toBe('line one\nline two\nline three')
  })

  it('a blank line starts a new paragraph', () => {
    const c = html('one\n\ntwo')
    const ps = c.querySelectorAll('p')
    expect(ps).toHaveLength(2)
    expect(c.querySelectorAll('br')).toHaveLength(0)
  })

  it('renders emphasis, strong, strikethrough and inline code', () => {
    const c = html('*em* **strong** ~~gone~~ `code`')
    expect(c.querySelector('em')?.textContent).toBe('em')
    expect(c.querySelector('strong')?.textContent).toBe('strong')
    expect(c.querySelector('del')?.textContent).toBe('gone')
    expect(c.querySelector('code')?.textContent).toBe('code')
  })

  it('fenced code is literal text with no highlighting', () => {
    const c = html('```js\nconst a = **b** <i>x</i>;\n```')
    const code = c.querySelector('pre code')
    expect(code?.textContent).toBe('const a = **b** <i>x</i>;\n')
    expect(code?.children).toHaveLength(0)
    expect(c.querySelector('i, strong')).toBeNull()
  })

  it('renders unordered, ordered and nested lists', () => {
    const c = html('- a\n- b\n  - c\n\n1. one\n2. two')
    expect(c.querySelectorAll('ul')).toHaveLength(2)
    expect(c.querySelectorAll('ol > li')).toHaveLength(2)
    expect(c.querySelectorAll('li')).toHaveLength(5)
  })

  it('task list checkboxes are disabled', () => {
    const c = html('- [x] done\n- [ ] todo')
    const boxes = c.querySelectorAll<HTMLInputElement>('input')
    expect(boxes).toHaveLength(2)
    for (const b of boxes) {
      expect(b.type).toBe('checkbox')
      expect(b.disabled).toBe(true)
    }
    expect(boxes[0].checked).toBe(true)
    expect(boxes[1].checked).toBe(false)
    boxes[1].click()
    expect(boxes[1].checked).toBe(false)
  })

  it('renders blockquote and hr', () => {
    const c = html('> quoted\n\n---\n\nafter')
    expect(c.querySelector('blockquote')?.textContent).toContain('quoted')
    expect(c.querySelectorAll('hr')).toHaveLength(1)
  })

  it('wraps a GFM table in div.md-table', () => {
    const c = html('| a | b |\n|---|---|\n| 1 | 2 |')
    const wrap = c.querySelector('div.md-table')
    expect(wrap).not.toBeNull()
    expect(wrap?.querySelector(':scope > table')).not.toBeNull()
    expect(c.querySelectorAll('thead th')).toHaveLength(2)
    expect(c.querySelectorAll('tbody td')).toHaveLength(2)
  })

  it.each(['# h1', '## h2', '### h3', '#### h4', '##### h5', '###### h6'])('heading %s becomes p.md-heading', (src) => {
    const c = html(src)
    expect(c.querySelector('h1, h2, h3, h4, h5, h6')).toBeNull()
    const p = c.querySelector('p.md-heading')
    expect(p?.textContent).toBe(src.replace(/^#+ /, ''))
  })

  it('setext headings too', () => {
    const c = html('Title\n=====\n\nSub\n---')
    expect(c.querySelector('h1, h2')).toBeNull()
    expect(c.querySelectorAll('p.md-heading')).toHaveLength(2)
  })

  it('empty body renders nothing', () => {
    expect(html('').innerHTML).toBe('')
  })

  it('very long input renders', () => {
    const text = Array.from({ length: 2000 }, (_, i) => `line ${String(i)} with **bold**`).join('\n\n')
    const c = html(text)
    expect(c.querySelectorAll('p')).toHaveLength(2000)
    const one = html('x'.repeat(200_000))
    expect(one.textContent).toHaveLength(200_000)
  })

  it('footnotes are unwrapped, content kept, nothing outside the allowlist', () => {
    const c = html('Text[^1]\n\n[^1]: the note')
    expect(c.textContent).toContain('Text')
    expect(c.textContent).toContain('the note')
    expect(c.querySelector('section, sup, aside')).toBeNull()
    expect(c.querySelector('[id]')).toBeNull()
    expectNoActiveAttributes(c)
  })
})

describe('Markdown: links', () => {
  it('https links open in a new tab with the exact rel', () => {
    const a = html('[site](https://example.org/x?y=1)').querySelector('a')
    expect(a?.getAttribute('href')).toBe('https://example.org/x?y=1')
    expect(a?.getAttribute('target')).toBe('_blank')
    expect(a?.getAttribute('rel')).toBe(EXACT_REL)
    expect(a?.textContent).toBe('site')
  })

  it('http links are allowed too', () => {
    expect(html('[s](http://example.org/)').querySelector('a')?.getAttribute('target')).toBe('_blank')
  })

  it('mailto has no target but keeps rel', () => {
    const a = html('[mail](mailto:a@example.org)').querySelector('a')
    expect(a?.getAttribute('href')).toBe('mailto:a@example.org')
    expect(a?.hasAttribute('target')).toBe(false)
    expect(a?.getAttribute('rel')).toBe(EXACT_REL)
  })

  it.each([
    ['relative', '[t](/t/1)', 't'],
    ['relative dot', '[t](../x)', 't'],
    ['javascript', '[t](javascript:alert(1))', 't'],
    ['JavaScript mixed case', '[t](JaVaScRiPt:alert(1))', 't'],
    ['data', '[t](data:text/html;base64,PHNjcmlwdD4=)', 't'],
    ['vbscript', '[t](vbscript:msgbox(1))', 't'],
    ['protocol-relative', '[t](//evil.example/x)', 't'],
    ['entity-encoded javascript', '[t](&#106;avascript:alert(1))', 't'],
    ['hex-entity javascript', '[t](&#x6A;avascript:alert(1))', 't'],
    ['file', '[t](file:///etc/passwd)', 't'],
    ['tab inside scheme', '[t](java\tscript:alert(1))', 't'],
  ])('%s link renders no anchor and keeps its text', (_n, src, text) => {
    const c = html(src)
    expect(c.querySelector('a')).toBeNull()
    expect(c.textContent).toContain(text)
    expect(c.innerHTML).not.toMatch(/href/i)
  })

  it('a rejected link keeps its formatted text in a span', () => {
    const c = html('[**bold**](javascript:alert(1))')
    expect(c.querySelector('a')).toBeNull()
    expect(c.querySelector('span > strong')?.textContent).toBe('bold')
  })

  it('autolinks: bare https:// and www. URLs get the safe link treatment', () => {
    const c = html('see https://example.org/a and www.example.com now')
    const anchors = [...c.querySelectorAll('a')]
    expect(anchors).toHaveLength(2)
    for (const a of anchors) {
      expect(a.getAttribute('target')).toBe('_blank')
      expect(a.getAttribute('rel')).toBe(EXACT_REL)
    }
    expect(anchors[0]?.getAttribute('href')).toBe('https://example.org/a')
    expect(anchors[1]?.getAttribute('href')).toMatch(/^https?:\/\/www\.example\.com\/?$/)
  })

  it('angle-bracket autolinks and email autolinks', () => {
    const c = html('<https://example.org> and a@example.org')
    const anchors = [...c.querySelectorAll('a')]
    expect(anchors.length).toBeGreaterThanOrEqual(1)
    expect(anchors[0]?.getAttribute('target')).toBe('_blank')
    for (const a of anchors) expect(a.getAttribute('rel')).toBe(EXACT_REL)
  })

  it('reference-style links work', () => {
    const c = html('[ref][1]\n\n[1]: https://example.org/ref')
    expect(c.querySelector('a')?.getAttribute('href')).toBe('https://example.org/ref')
  })

  it('reference-style link to an unsafe URL becomes text', () => {
    const c = html('[ref][1]\n\n[1]: javascript:alert(1)')
    expect(c.querySelector('a')).toBeNull()
    expect(c.textContent).toContain('ref')
  })

  it('link titles do not become attributes', () => {
    const a = html('[t](https://example.org "a title")').querySelector('a')
    expect(a?.hasAttribute('title')).toBe(false)
    expect(a?.getAttributeNames().sort()).toEqual(['href', 'rel', 'target'])
  })

  it('an unsafe URL with a title still yields no anchor', () => {
    expect(html('[t](javascript:alert(1) "x")').querySelector('a')).toBeNull()
  })
})

describe('Markdown: images', () => {
  it('shows alt text only, no <img>, no network request', () => {
    const c = html('![the alt](https://tracker.example/pixel.png)')
    expect(c.querySelector('img')).toBeNull()
    const span = c.querySelector('span.md-image')
    expect(span?.textContent).toBe('the alt')
    expect(c.innerHTML).not.toContain('tracker.example')
    expect(c.innerHTML).not.toContain('src')
  })

  it('reference-style and data-URL images are alt text too', () => {
    const c = html('![a][1] ![b](data:image/png;base64,AAAA)\n\n[1]: https://t.example/x.png')
    expect(c.querySelector('img')).toBeNull()
    expect([...c.querySelectorAll('span.md-image')].map((e) => e.textContent)).toEqual(['a', 'b'])
  })

  it('an image inside a link keeps the link and drops the image source', () => {
    const c = html('[![alt](https://t.example/x.png)](https://example.org)')
    expect(c.querySelector('img')).toBeNull()
    expect(c.querySelector('a')?.getAttribute('href')).toBe('https://example.org/')
    expect(c.innerHTML).not.toContain('t.example')
  })
})

describe('Markdown: raw HTML stays literal text', () => {
  const payloads = [
    '<script>alert(1)</script>',
    '<img src=x onerror=alert(1)>',
    '<a href="javascript:alert(1)">x</a>',
    '<iframe src="https://evil.example"></iframe>',
    '<style>body{display:none}</style>',
    '<svg onload=alert(1)></svg>',
    '<div onclick="alert(1)" style="x">hi</div>',
    '<b>bold</b>',
    '<!-- comment -->',
  ]

  it.each(payloads)('%s', (payload) => {
    const c = html(payload)
    expect(c.querySelector(FORBIDDEN)).toBeNull()
    expect(c.querySelector('a, b, div > div, details, form, input')).toBeNull()
    expect(c.textContent).toContain(payload.replace(/^<!-- | -->$/g, '').slice(0, 6))
    expectNoActiveAttributes(c)
  })

  it('raw tags are shown as text, inline and block', () => {
    expect(html('x <img src=x onerror=alert(1)> y').textContent).toBe('x <img src=x onerror=alert(1)> y')
    expect(html('<script>alert(1)</script>').textContent).toContain('<script>alert(1)</script>')
  })

  it('a mixed hostile document has no on* or style attributes anywhere', () => {
    const c = html(
      [
        '# T <img src=x onerror=alert(1)>',
        '',
        '<div style="x" onclick="y">z</div>',
        '',
        '| a <b onmouseover=1> | b |',
        '|---|---|',
        '| <script>1</script> | [x](javascript:1) |',
        '',
        '- <svg onload=1>',
        '> <iframe srcdoc="x">',
        '',
        '![<script>](x)',
      ].join('\n'),
    )
    expect(c.querySelector(FORBIDDEN)).toBeNull()
    expectNoActiveAttributes(c)
    expect(c.querySelector('a')).toBeNull()
  })

  it('no element outside the allowlist ever appears (sampled over many constructs)', () => {
    const allowed = new Set(
      'p br strong em del a code pre blockquote ul ol li input hr table thead tbody tr th td div span'.split(' '),
    )
    const c = html(
      '# h\n\n*a* **b** ~~c~~ `d`\n\n```\ne\n```\n\n- [x] t\n\n1. o\n\n> q\n\n---\n\n| a | b |\n|-|-|\n| 1 | 2 |\n\nfn[^1]\n\n[^1]: n\n\nwww.x.org ![i](https://x/y)',
    )
    for (const el of c.querySelectorAll('*')) expect(allowed.has(el.tagName.toLowerCase()), el.tagName).toBe(true)
  })
})
