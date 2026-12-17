import { describe, expect, it } from 'vitest'
import type { components } from '../../src/api/schema'
import { chromosomeLabel, chromosomes, otherSequences } from '../../src/genome/sequenceLabels'

type Sequence = components['schemas']['Sequence']

const seq = (name: string, aliases: string[] = []): Sequence => ({ name, length: 100, aliases })

describe('chromosomes and otherSequences', () => {
  const list = [seq('NC_000001.1'), seq('NW_001.1'), seq('NC_000002.1'), seq('scaffold_1')]

  it('split the list by the NC_ prefix, keeping order', () => {
    expect(chromosomes(list).map((s) => s.name)).toEqual(['NC_000001.1', 'NC_000002.1'])
    expect(otherSequences(list).map((s) => s.name)).toEqual(['NW_001.1', 'scaffold_1'])
  })

  it('together cover every sequence exactly once', () => {
    expect(chromosomes(list).length + otherSequences(list).length).toBe(list.length)
  })

  it('handle an empty list', () => {
    expect(chromosomes([])).toEqual([])
    expect(otherSequences([])).toEqual([])
  })

  it('match the prefix case-sensitively', () => {
    expect(chromosomes([seq('nc_1')])).toEqual([])
    expect(otherSequences([seq('nc_1')])).toHaveLength(1)
  })
})

describe('chromosomeLabel', () => {
  it('shows the first alias in parentheses', () => {
    expect(chromosomeLabel(seq('NC_000001.1', ['1', 'chr1']))).toBe('NC_000001.1 (1)')
  })

  it('is the bare name without aliases', () => {
    expect(chromosomeLabel(seq('NW_001.1'))).toBe('NW_001.1')
  })

  it('ignores an alias equal to the name', () => {
    expect(chromosomeLabel(seq('X', ['X']))).toBe('X')
  })

  it('ignores a first alias that is not printable ASCII', () => {
    expect(chromosomeLabel(seq('NC_1', ['chré']))).toBe('NC_1')
    expect(chromosomeLabel(seq('NC_1', ['']))).toBe('NC_1')
  })

  it('uses only the first alias', () => {
    expect(chromosomeLabel(seq('NC_1', ['é', 'chr1']))).toBe('NC_1')
  })
})
