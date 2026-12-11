import { describe, expect, it } from 'vitest'
import { RESET_PASSWORD_PATH, SIGN_IN_PATH, SIGN_UP_PATH, safeReturnPath, signInPath } from '../../src/account/paths'

describe('constants', () => {
  it('match the links the CLI prints', () => {
    expect([SIGN_IN_PATH, SIGN_UP_PATH, RESET_PASSWORD_PATH]).toEqual(['/signin', '/signup', '/reset-password'])
  })
})

describe('safeReturnPath', () => {
  it.each([
    ['/', '/'],
    ['/?assembly=x&loc=y', '/?assembly=x&loc=y'],
    ['/t/123#c4', '/t/123#c4'],
    ['/t/123?x=1#c4', '/t/123?x=1#c4'],
    ['/a/b/c', '/a/b/c'],
    ['/%2F%2Fevil.com', '/%2F%2Fevil.com'], // still a path on this origin
    ['/signinx', '/signinx'],
    ['/threads/signin', '/threads/signin'],
  ])('keeps %j', (raw, want) => {
    expect(safeReturnPath(raw)).toBe(want)
  })

  it.each([
    null,
    '',
    'evil',
    '//evil.com',
    '///evil.com',
    '/\\evil.com',
    '\\\\evil',
    '\\evil',
    'https://evil.com',
    'http://evil.com/x',
    'javascript:alert(1)',
    'data:text/html,hi',
    ' /x',
    '/\tevil.com',
    '/\nevil',
    '/\revil',
    '/a\u0000b',
    '/a\u007fb',
    '/signin',
    '/signin?next=/x',
    '/signin#x',
    '/signup',
    '/signup?token=abc',
    '/reset-password',
    '/reset-password#tok',
  ])('replaces %j with /', (raw) => {
    expect(safeReturnPath(raw)).toBe('/')
  })

  it('keeps a very long same-origin path intact and does not throw', () => {
    const long = '/' + 'a'.repeat(100_000)
    expect(safeReturnPath(long)).toBe(long)
  })

  it('never returns something that could leave the origin', () => {
    const hostile = ['//a', '/\\a', 'https://a', '/@a', '/%5Ca']
    for (const h of hostile) {
      const out = safeReturnPath(h)
      expect(out.startsWith('/')).toBe(true)
      expect(out.startsWith('//')).toBe(false)
      expect(new URL(out, 'https://app.example').origin).toBe('https://app.example')
    }
  })
})

describe('auth pages are matched the way the router matches', () => {
  it.each(['/SignIn', '/signin/', '/signin/.', '/SIGNUP', '/Reset-Password/', '/SIGNIN?next=/x', '/signup//'])(
    'replaces %j with /',
    (raw) => {
      expect(safeReturnPath(raw)).toBe('/')
    },
  )

  it.each(['/signinx', '/signin-help', '/signin/help', '/signups', '/reset-passwords'])('keeps %j as is', (raw) => {
    expect(safeReturnPath(raw)).toBe(raw)
  })

  it('signInPath treats a differently cased auth page as no target', () => {
    expect(signInPath('/SignIn')).toBe('/signin')
    expect(signInPath('/signin/')).toBe('/signin')
  })
})

describe('dot segments', () => {
  // new URL() normalises '/.//evil.com' to the pathname '//evil.com', which is protocol-relative.
  it.each(['/.//evil.com', '/..//evil.com', '/a/..//evil.com', '/a/../..//evil.com'])(
    'does not turn %j into a protocol-relative path',
    (raw) => {
      const out = safeReturnPath(raw)
      expect(out.startsWith('//')).toBe(false)
      expect(new URL(out, 'https://app.example').origin).toBe('https://app.example')
    },
  )
})

describe('signInPath', () => {
  it('is plain /signin for the home page', () => {
    expect(signInPath('/')).toBe('/signin')
  })

  it('is plain /signin when the current page is an auth page', () => {
    expect(signInPath('/signin?next=%2Fx')).toBe('/signin')
    expect(signInPath('/signup')).toBe('/signin')
    expect(signInPath('/reset-password')).toBe('/signin')
  })

  it('encodes a normal path as next', () => {
    expect(signInPath('/t/123#c4')).toBe('/signin?next=%2Ft%2F123%23c4')
    expect(signInPath('/?assembly=a&loc=b')).toBe('/signin?next=%2F%3Fassembly%3Da%26loc%3Db')
  })

  it('round-trips through safeReturnPath', () => {
    const target = '/?assembly=GCF_000000001.1&loc=NC_000001.1%3A1..50'
    const next = new URL(signInPath(target), 'https://x.test').searchParams.get('next')
    expect(safeReturnPath(next)).toBe(target)
  })

  it('an unsafe target falls back to /signin', () => {
    expect(signInPath('//evil.com')).toBe('/signin')
  })
})
