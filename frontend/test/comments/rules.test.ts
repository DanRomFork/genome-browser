import { describe, expect, it } from 'vitest'
import { COMMENT_BODY_MAX, commentBodyProblem } from '../../src/comments/rules'

const LONG = 'Use at most 10,000 characters.'
const CONTROL = 'Do not use control characters.'
const BLANK = 'Write a comment.'

describe('commentBodyProblem (CommentBody.from: code points, control characters, blank)', () => {
  it('accepts ordinary text exactly as typed, including Markdown and HTML-looking text', () => {
    expect(commentBodyProblem('Looks like a **splice** variant <b>x</b>')).toBeUndefined()
  })

  it('accepts text with leading and trailing spaces around content', () => {
    expect(commentBodyProblem('  hi  ')).toBeUndefined()
  })

  describe('length counts code points', () => {
    it('10,000 ASCII characters are fine and 10,001 are not', () => {
      expect(COMMENT_BODY_MAX).toBe(10_000)
      expect(commentBodyProblem('a'.repeat(10_000))).toBeUndefined()
      expect(commentBodyProblem('a'.repeat(10_001))).toBe(LONG)
    })

    it('10,000 astral characters (20,000 UTF-16 units) are fine and 10,001 are not', () => {
      expect(commentBodyProblem('\u{1F9EC}'.repeat(10_000))).toBeUndefined()
      expect(commentBodyProblem('\u{1F9EC}'.repeat(10_001))).toBe(LONG)
    })

    it('mixed astral and BMP characters are counted per code point', () => {
      expect(commentBodyProblem('a\u{1F9EC}'.repeat(5_000))).toBeUndefined()
      expect(commentBodyProblem('a\u{1F9EC}'.repeat(5_000) + 'b')).toBe(LONG)
    })

    it('reports length before control characters and blank, like the server', () => {
      expect(commentBodyProblem('\u0001'.repeat(10_001))).toBe(LONG)
      expect(commentBodyProblem(' '.repeat(10_001))).toBe(LONG)
    })
  })

  describe('control characters', () => {
    it.each([
      ['NUL', 0x00],
      ['SOH', 0x01],
      ['BEL', 0x07],
      ['BS', 0x08],
      ['VT', 0x0b],
      ['FF', 0x0c],
      ['ESC', 0x1b],
      ['FS', 0x1c],
      ['US', 0x1f],
      ['DEL', 0x7f],
      ['C1 start', 0x80],
      ['NEL', 0x85],
      ['C1 end', 0x9f],
    ])('rejects %s (U+%s)', (_name, cp) => {
      const ch = String.fromCodePoint(cp)
      expect(commentBodyProblem(`a${ch}b`)).toBe(CONTROL)
      expect(commentBodyProblem(`${ch}text`)).toBe(CONTROL)
      expect(commentBodyProblem(`text${ch}`)).toBe(CONTROL)
    })

    it('rejects a control character even when the rest is blank', () => {
      expect(commentBodyProblem('\u0000')).toBe(CONTROL)
      expect(commentBodyProblem(' \u0001 ')).toBe(CONTROL)
    })

    it.each([
      ['tab', '\t'],
      ['line feed', '\n'],
      ['carriage return', '\r'],
    ])('allows %s inside text', (_name, ch) => {
      expect(commentBodyProblem(`a${ch}b`)).toBeUndefined()
      expect(commentBodyProblem(`line one${ch}line two${ch}`)).toBeUndefined()
    })

    it('allows CRLF line breaks and multi-line bodies', () => {
      expect(commentBodyProblem('one\r\ntwo\r\n\r\nthree')).toBeUndefined()
    })

    it('does not treat other format or separator characters as control (zero-width, line separator)', () => {
      expect(commentBodyProblem('a​b')).toBeUndefined() // Cf
      expect(commentBodyProblem('a b')).toBeUndefined() // Zl
      expect(commentBodyProblem('a b')).toBeUndefined() // Zp
    })
  })

  describe('lone surrogates', () => {
    it('rejects a lone high surrogate', () => {
      expect(commentBodyProblem('a\uD83Db')).toBe(CONTROL)
      expect(commentBodyProblem('text\uD83D')).toBe(CONTROL)
    })

    it('rejects a lone low surrogate', () => {
      expect(commentBodyProblem('a\uDC00b')).toBe(CONTROL)
      expect(commentBodyProblem('\uDC00')).toBe(CONTROL)
    })

    it('rejects reversed surrogates', () => {
      expect(commentBodyProblem('\uDC00\uD83D')).toBe(CONTROL)
    })

    it('accepts a proper pair', () => {
      expect(commentBodyProblem('a🧬 b')).toBeUndefined()
    })
  })

  describe('blank (Java String.strip())', () => {
    it('rejects the empty string', () => {
      expect(commentBodyProblem('')).toBe(BLANK)
    })

    it.each([
      ['spaces', '   '],
      ['tab, LF, CR', '\t\n\r'],
      ['mixed ASCII whitespace', ' \t\r\n '],
      ['ideographic space U+3000', '　'],
      ['en space U+2002', ' '],
      ['em space U+2003', ' '],
      ['thin space U+2009', ' '],
      ['hair space U+200A', ' '],
      ['ogham space U+1680', ' '],
      ['line separator U+2028', ' '],
      ['paragraph separator U+2029', ' '],
      ['medium math space U+205F', ' '],
    ])('rejects a body of only %s (Java strip removes it)', (_name, text) => {
      expect(commentBodyProblem(text)).toBe(BLANK)
    })

    it.each([
      ['no-break space U+00A0', ' '],
      ['figure space U+2007', ' '],
      ['narrow no-break space U+202F', ' '],
    ])('accepts a body of only %s (Java strip does NOT remove it; JS trim would)', (_name, text) => {
      expect(text.trim()).toBe('') // the trap: JS thinks it is blank
      expect(commentBodyProblem(text)).toBeUndefined()
      expect(commentBodyProblem(` ${text} `)).toBeUndefined()
    })

    it('accepts U+FEFF and zero-width space alone (not Java whitespace; JS trim removes U+FEFF)', () => {
      expect(commentBodyProblem('﻿')).toBeUndefined()
      expect(commentBodyProblem('​')).toBeUndefined()
    })

    it('accepts one visible character among whitespace', () => {
      expect(commentBodyProblem('\n\n.\n')).toBeUndefined()
    })
  })
})
