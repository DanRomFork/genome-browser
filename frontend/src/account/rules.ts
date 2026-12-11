// Client-side mirrors of the domain rules (AccountPolicy.scala, EmailAddress, DisplayName); the server stays the authority.
export const PASSWORD_MIN = 12
export const PASSWORD_MAX = 256
export const DISPLAY_NAME_MAX = 60
export const EMAIL_MAX = 254
const EMAIL_PATTERN = /^[!-?[-~]+@[!-?[-~]+$/

const codePoints = (s: string) => Array.from(s).length

// Java's String.strip() (Character.isWhitespace): space separators except the no-break ones (U+00A0, U+2007,
// U+202F), line/paragraph separators, and the ASCII controls U+0009–U+000D and U+001C–U+001F. JS trim() also removes
// the no-break spaces and U+FEFF, which would make the client count differently from the server.
const NO_BREAK_SPACES = [0xa0, 0x2007, 0x202f]

function isJavaWhitespace(char: string): boolean {
  const cp = char.codePointAt(0) ?? 0
  if ((cp >= 0x09 && cp <= 0x0d) || (cp >= 0x1c && cp <= 0x1f)) return true
  return /[\p{Zs}\p{Zl}\p{Zp}]/u.test(char) && !NO_BREAK_SPACES.includes(cp)
}

/** Trims the way the server does (Java `strip()`). */
export function strip(s: string): string {
  const chars = Array.from(s)
  let start = 0
  let end = chars.length
  while (start < end && isJavaWhitespace(chars[start] ?? '')) start++
  while (end > start && isJavaWhitespace(chars[end - 1] ?? '')) end--
  return chars.slice(start, end).join('')
}

export function emailProblem(raw: string): string | undefined {
  // The server strips and lower-cases before checking the pattern (which has no A-Z).
  const email = strip(raw).toLowerCase()
  if (email === '') return 'Enter your email.'
  if (email.length < 3 || email.length > EMAIL_MAX || !EMAIL_PATTERN.test(email))
    return 'Enter a valid email address, using only plain letters, digits and symbols.'
  return undefined
}

export function displayNameProblem(raw: string): string | undefined {
  const name = strip(raw.normalize('NFC'))
  const length = codePoints(name)
  if (length < 1) return 'Enter a display name.'
  if (length > DISPLAY_NAME_MAX) return `Use at most ${String(DISPLAY_NAME_MAX)} characters.`
  if (/[\p{Cc}\p{Zl}\p{Zp}]/u.test(name)) return 'Do not use control or line separator characters.'
  // Like Java's equalsIgnoreCase, which compares both case foldings (e.g. U+017F long s upper-cases to S).
  if (name.toLowerCase() === 'deleted user' || name.toUpperCase() === 'DELETED USER')
    return 'This display name is reserved. Choose another.'
  return undefined
}

export function newPasswordProblem(raw: string): string | undefined {
  const length = codePoints(raw.normalize('NFKC'))
  if (length < PASSWORD_MIN) return `Use at least ${String(PASSWORD_MIN)} characters.`
  if (length > PASSWORD_MAX) return `Use at most ${String(PASSWORD_MAX)} characters.`
  return undefined
}
