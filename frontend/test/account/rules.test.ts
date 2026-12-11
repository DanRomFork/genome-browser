import { describe, expect, it } from 'vitest'
import { displayNameProblem, emailProblem, newPasswordProblem, strip } from '../../src/account/rules'

// Mirrors backend/domain .../accounts: EmailAddress, DisplayName, NewPassword and AccountPolicy (see their suites).
// Built from code points: editors and formatters turn the literal characters into plain spaces or line breaks.
const NBSP = String.fromCharCode(0xa0)
const LS = String.fromCharCode(0x2028)
const PS = String.fromCharCode(0x2029)
const ch = (...cps: number[]) => String.fromCodePoint(...cps)
const DECOMPOSED_E = String.fromCodePoint(0x65, 0x301) // e + combining acute accent
const rep = (s: string, n: number) => s.repeat(n)
const ok = (r: string | undefined) => r === undefined

describe('emailProblem (EmailAddress.from: strip, lowercase, 3..254, printable ASCII, one @)', () => {
  const valid = [
    'a@b',
    'ann@example.org',
    '  ann@example.org  ',
    'first.last+tag@sub.example.org',
    "!#$%&'*+-/=?^_`{|}~@x.y",
    `${rep('a', 252)}@b`.slice(0, 254), // 254 characters
    `${rep('a', 250)}@b.c`,
  ]
  it.each(valid)('accepts %j', (raw) => {
    expect(emailProblem(raw)).toBeUndefined()
  })

  it('accepts exactly 254 characters and rejects 255', () => {
    const at254 = `${rep('a', 252)}@b`
    expect(at254).toHaveLength(254)
    expect(ok(emailProblem(at254))).toBe(true)
    expect(ok(emailProblem(`a${at254}`))).toBe(false)
  })

  const invalid = [
    '',
    '   ',
    'a',
    'ab',
    'a@',
    '@b',
    '@',
    'a@@b',
    'a@b@c',
    'a b@c.d',
    'ann @example.org',
    'ann@exa mple.org',
    'ann@exämple.org',
    'äann@example.org',
    'ann\t@example.org',
    'ann@example.org\u0000',
    '{ann}@example.orgé',
  ]
  it.each(invalid)('rejects %j', (raw) => {
    expect(ok(emailProblem(raw))).toBe(false)
  })

  it('an empty email says to enter it', () => {
    expect(emailProblem('')).toBe('Enter your email.')
    expect(emailProblem('   ')).toBe('Enter your email.')
  })

  // The backend lowercases before it checks the pattern, whose character classes leave out A-Z; so a mixed-case
  // address is valid there (and is stored lowercased).
  it.each(['Ann@Example.org', 'ANN@EXAMPLE.ORG', 'ann@Example.org'])('accepts upper case letters: %j', (raw) => {
    expect(emailProblem(raw)).toBeUndefined()
  })
})

describe('displayNameProblem (DisplayName.from: NFC, strip, 1..60 code points, no Cc/Zl/Zp, not "deleted user")', () => {
  it.each([
    'Ann',
    ' Ann ',
    '\tAnn\n',
    'Ann Lee',
    'Ann  Lee',
    'Zoë',
    '李雷',
    '😀',
    rep('a', 60),
    rep('😀', 60),
    rep(DECOMPOSED_E, 60), // 120 code points raw, 60 after NFC
    `Ann${ch(0x200d)}Lee`, // zero-width joiner is a format character, allowed
    'deleted users',
    'deleted  user',
    'undeleted user',
  ])('accepts %j', (raw) => {
    expect(displayNameProblem(raw)).toBeUndefined()
  })

  it.each([
    ['', 'Enter a display name.'],
    ['   ', 'Enter a display name.'],
    ['\t\n', 'Enter a display name.'],
    [rep('a', 61), 'Use at most 60 characters.'],
    [rep('😀', 61), 'Use at most 60 characters.'],
    [rep(DECOMPOSED_E, 61), 'Use at most 60 characters.'],
  ])('rejects %j with the length message', (raw, message) => {
    expect(displayNameProblem(raw)).toBe(message)
  })

  it.each(['A\u0000B', 'A\tB', 'A\nB', 'A\rB', 'A\u007fB', 'A\u0085B', `A${LS}B`, `A${PS}B`, 'A\u001bB'])(
    'rejects an inner control or separator character: %j',
    (raw) => {
      expect(displayNameProblem(raw)).toBe('Do not use control or line separator characters.')
    },
  )

  it.each(['deleted user', 'Deleted User', 'DELETED USER', '  Deleted User  ', 'dElEtEd UsEr'])(
    'rejects the reserved name %j in any case, trimmed',
    (raw) => {
      expect(displayNameProblem(raw)).toBe('This display name is reserved. Choose another.')
    },
  )

  it('counts the length after NFC and trimming, so a decomposed name is not over the limit', () => {
    expect(displayNameProblem(`  ${rep(DECOMPOSED_E, 60)}  `)).toBeUndefined()
  })

  // Java's String.strip() trims Character.isWhitespace characters, which excludes the no-break space; JS trim() removes it.
  // So a 60-character name with a trailing no-break space is 61 characters to the backend.
  it('does not trim a no-break space, as the backend does not', () => {
    expect(displayNameProblem(`${rep('a', 60)}${NBSP}`)).toBe('Use at most 60 characters.')
  })
})

describe('newPasswordProblem (NewPassword.from: NFKC, 12..256 code points, nothing trimmed)', () => {
  it.each([
    [rep('a', 12), true],
    [rep('a', 11), false],
    [rep('a', 256), true],
    [rep('a', 257), false],
    ['', false],
    [rep(' ', 12), true], // whitespace counts, and is not trimmed
    [rep('😀', 12), true], // 12 code points, 24 UTF-16 units
    [rep('😀', 11), false],
    [rep('😀', 256), true],
    [rep('😀', 257), false],
    [rep('Ａ', 12), true], // full-width: NFKC maps to ASCII, still 12
    [rep('Ａ', 11), false],
    [rep('ﬁ', 6), true], // ligature expands to "fi": 6 become 12
    [rep('ﬁ', 5), false],
    [rep('ﬁ', 128), true], // 256 after NFKC
    [rep('ﬁ', 129), false], // 258 after NFKC
    [rep(DECOMPOSED_E, 12), true], // composes to é: 12
    [rep(DECOMPOSED_E, 11), false],
    [rep(DECOMPOSED_E, 256), true],
    [rep(DECOMPOSED_E, 257), false],
    ['①'.repeat(12), true],
    ['㌀'.repeat(3), true], // expands to 4+ code points each under NFKC: 3 x 4 = 12
  ] as const)('%j.length-based case is valid=%s', (raw, valid) => {
    expect(ok(newPasswordProblem(raw))).toBe(valid)
  })

  it('messages name the bounds', () => {
    expect(newPasswordProblem('short')).toBe('Use at least 12 characters.')
    expect(newPasswordProblem(rep('a', 257))).toBe('Use at most 256 characters.')
  })
})

describe('strip (Java String.strip(): Character.isWhitespace)', () => {
  it.each([
    ['space', 0x20],
    ['tab', 0x09],
    ['line feed', 0x0a],
    ['vertical tab', 0x0b],
    ['form feed', 0x0c],
    ['carriage return', 0x0d],
    ['file separator U+001C', 0x1c],
    ['group separator U+001D', 0x1d],
    ['record separator U+001E', 0x1e],
    ['unit separator U+001F', 0x1f],
    ['ideographic space U+3000', 0x3000],
    ['line separator U+2028', 0x2028],
    ['paragraph separator U+2029', 0x2029],
    ['en space U+2002', 0x2002],
    ['thin space U+2009', 0x2009],
    ['ogham space mark U+1680', 0x1680],
  ])('removes %s from both ends', (_label, cp) => {
    expect(strip(`${ch(cp)}${ch(cp)}ab${ch(cp)}`)).toBe('ab')
  })

  it.each([
    ['no-break space U+00A0', 0xa0],
    ['figure space U+2007', 0x2007],
    ['narrow no-break space U+202F', 0x202f],
    ['byte order mark U+FEFF', 0xfeff],
    ['zero-width space U+200B', 0x200b],
    ['next line U+0085', 0x85],
    ['NUL', 0x00],
  ])('keeps %s', (_label, cp) => {
    const text = `${ch(cp)}ab${ch(cp)}`
    expect(strip(text)).toBe(text)
  })

  it('only strips the ends, not the inside', () => {
    expect(strip(' a b\tc ')).toBe('a b\tc')
  })

  it('strips around a kept character', () => {
    expect(strip(` ${ch(0xa0)}ab `)).toBe(`${ch(0xa0)}ab`)
  })

  it('handles empty, all-whitespace and astral text', () => {
    expect(strip('')).toBe('')
    expect(strip(`  ${ch(0x3000)} `)).toBe('')
    expect(strip(` ${ch(0x1f600)} `)).toBe(ch(0x1f600))
  })
})

describe('reserved name compared like equalsIgnoreCase', () => {
  it('a long s (U+017F) in "deleted user" is reserved: it upper-cases to S', () => {
    const name = `deleted u${ch(0x17f)}er`
    expect(displayNameProblem(name)).toBe('This display name is reserved. Choose another.')
  })

  it('a no-break space around the name is not trimmed, so the name is not reserved but is accepted', () => {
    expect(displayNameProblem(`${ch(0xa0)}Deleted User`)).toBeUndefined()
  })

  it('an ideographic space around the name is trimmed, so it is reserved', () => {
    expect(displayNameProblem(`${ch(0x3000)}Deleted User${ch(0x3000)}`)).toBe(
      'This display name is reserved. Choose another.',
    )
  })
})

describe('email with Java strip and lower-casing', () => {
  it('trims U+3000 and keeps a no-break space (which is then not a valid character)', () => {
    expect(emailProblem(`${ch(0x3000)}ann@example.org${ch(0x3000)}`)).toBeUndefined()
    expect(emailProblem(`${ch(0xa0)}ann@example.org`)).toMatch(/valid email address/)
  })

  it('an all-whitespace email asks for the email', () => {
    expect(emailProblem(ch(0x3000))).toBe('Enter your email.')
  })
})
