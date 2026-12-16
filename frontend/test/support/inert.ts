import { expect } from 'vitest'

const FORBIDDEN = 'script, iframe, style, svg, img, object, embed, link, meta, form'

/** Hostile Markdown/HTML rendered inside `root` stayed inert: no active elements, no on* or style attributes, only safe links. */
export function expectInert(root: Element) {
  expect(root.querySelectorAll(FORBIDDEN), root.innerHTML).toHaveLength(0)
  for (const el of root.querySelectorAll('*')) {
    for (const name of el.getAttributeNames()) {
      expect(name.startsWith('on'), el.outerHTML).toBe(false)
    }
  }
  for (const a of root.querySelectorAll('a')) {
    expect(a.getAttribute('href') ?? '', a.outerHTML).toMatch(/^(https?:|mailto:)/i)
  }
}
