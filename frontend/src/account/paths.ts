export const SIGN_IN_PATH = '/signin'
// /signup and /reset-password must match the links printed by SiteUrl.scala (the CLI).
export const SIGN_UP_PATH = '/signup'
export const RESET_PASSWORD_PATH = '/reset-password'

const AUTH_PATHS = [SIGN_IN_PATH, SIGN_UP_PATH, RESET_PASSWORD_PATH]
const ORIGIN = 'https://app.invalid'

/** A same-origin path to navigate to after sign-in; anything else (or an auth page) becomes '/'. */
export function safeReturnPath(raw: string | null): string {
  if (raw === null || !raw.startsWith('/') || raw.startsWith('//')) return '/'
  if (raw.includes('\\') || /\p{Cc}/u.test(raw)) return '/'
  let url: URL
  try {
    url = new URL(raw, ORIGIN)
  } catch {
    return '/'
  }
  // Dot segments can normalise to a protocol-relative path (`/..//evil.com` → `//evil.com`), so check after parsing.
  // The origin check is defence in depth (a single leading `/` without `\` cannot change it).
  if (url.origin !== ORIGIN || url.pathname.startsWith('//') || isAuthPath(url.pathname)) return '/'
  return url.pathname + url.search + url.hash
}

/** react-router matches paths case-insensitively and ignores a trailing slash, so compare the same way. */
function isAuthPath(pathname: string): boolean {
  const normalised = pathname.toLowerCase().replace(/\/+$/, '')
  return AUTH_PATHS.includes(normalised)
}

/** '/signin' when there is nowhere useful to return to. */
export function signInPath(next: string): string {
  const target = safeReturnPath(next)
  return target === '/' ? SIGN_IN_PATH : `${SIGN_IN_PATH}?next=${encodeURIComponent(target)}`
}
