const ALLOWED_PROTOCOLS = new Set(['http:', 'https:', 'mailto:'])

/** The href to render, or undefined when the URL is not an absolute http, https or mailto URL (D27). */
export function safeHref(url: string): string | undefined {
  // new URL in a try rather than URL.parse: URL.parse needs Chrome 126 / Safari 18, newer than the build's targets.
  let parsed: URL
  try {
    parsed = new URL(url)
  } catch {
    return undefined
  }
  return ALLOWED_PROTOCOLS.has(parsed.protocol) ? parsed.href : undefined
}
