import { describe, expect, it } from 'vitest'
import { visibleLocation, type ViewState } from '../../src/genome/jbrowse'

const state = (session: unknown): ViewState => ({ session })
const withText = (visibleLocStrings: unknown) => state({ view: { visibleLocStrings } })

describe('visibleLocation', () => {
  it('returns a single region as shown', () => {
    expect(visibleLocation(withText('NC_000001.1:1..5,000'))).toBe('NC_000001.1:1..5,000')
  })

  it('passes thousands separators through unchanged', () => {
    expect(visibleLocation(withText('NC_000001.1:1,001..2,000'))).toBe('NC_000001.1:1,001..2,000')
  })

  it('keeps a reference name that contains a colon', () => {
    expect(visibleLocation(withText('HLA-A*01:01:1..50'))).toBe('HLA-A*01:01:1..50')
  })

  it('trims surrounding whitespace', () => {
    expect(visibleLocation(withText('  NC_000001.1:1..50 \n'))).toBe('NC_000001.1:1..50')
  })

  it('is undefined for several regions (space separated)', () => {
    expect(visibleLocation(withText('NC_000001.1:1..50 NC_000002.1:1..50'))).toBeUndefined()
  })

  it.each(['', '   '])('is undefined for empty text %j', (text) => {
    expect(visibleLocation(withText(text))).toBeUndefined()
  })

  it.each([undefined, null, 5, ['a:1..2']])('is undefined for a non-string %j', (value) => {
    expect(visibleLocation(withText(value))).toBeUndefined()
  })

  it('is undefined when the session or view is missing', () => {
    expect(visibleLocation(state(undefined))).toBeUndefined()
    expect(visibleLocation(state({}))).toBeUndefined()
    expect(visibleLocation({})).toBeUndefined()
  })
})
