import { describe, expect, it } from 'vitest'
import { featureItems, partAt, type PlainFeature } from '../../src/comments/featureParts'

const exon = (start: number, end: number) => ({ type: 'exon', start, end })

function transcript(over: Partial<PlainFeature> = {}): PlainFeature {
  return {
    id: 'rna-XM_900001.1',
    start: 600,
    end: 1200,
    hasParent: true,
    type: 'mRNA',
    strand: 1,
    // exons [600,800) and [900,1200): intron [800,900)
    children: [exon(600, 800), exon(900, 1200)],
    ...over,
  }
}

describe('partAt', () => {
  it('finds the exon containing a base, at its first and last base', () => {
    const f = transcript()
    expect(partAt(f, 600)).toEqual({ part: 'exon', start: 600, end: 800 })
    expect(partAt(f, 799)).toEqual({ part: 'exon', start: 600, end: 800 })
    expect(partAt(f, 900)).toEqual({ part: 'exon', start: 900, end: 1200 })
    expect(partAt(f, 1199)).toEqual({ part: 'exon', start: 900, end: 1200 })
  })

  it('finds the intron between exons, at both edges (a.end and b.start - 1)', () => {
    const f = transcript()
    expect(partAt(f, 800)).toEqual({ part: 'intron', start: 800, end: 900 })
    expect(partAt(f, 850)).toEqual({ part: 'intron', start: 800, end: 900 })
    expect(partAt(f, 899)).toEqual({ part: 'intron', start: 800, end: 900 })
  })

  it('is genomic, so a minus-strand transcript (exons listed in transcript order) gives the same spans', () => {
    const f = transcript({ children: [exon(900, 1200), exon(600, 800)] })
    expect(partAt(f, 700)).toEqual({ part: 'exon', start: 600, end: 800 })
    expect(partAt(f, 850)).toEqual({ part: 'intron', start: 800, end: 900 })
    expect(partAt(f, 1000)).toEqual({ part: 'exon', start: 900, end: 1200 })
  })

  it('touching exons have no intron between them', () => {
    const f = transcript({ children: [exon(600, 800), exon(800, 1000)] })
    expect(partAt(f, 799)).toEqual({ part: 'exon', start: 600, end: 800 })
    expect(partAt(f, 800)).toEqual({ part: 'exon', start: 800, end: 1000 })
  })

  it('a single exon has no intron, and a click outside it gives nothing', () => {
    const f = transcript({ children: [exon(600, 800)] })
    expect(partAt(f, 700)).toEqual({ part: 'exon', start: 600, end: 800 })
    expect(partAt(f, 599)).toBeUndefined()
    expect(partAt(f, 800)).toBeUndefined()
    expect(partAt(f, 5000)).toBeUndefined()
  })

  it('a click before the first exon or after the last gives nothing', () => {
    const f = transcript()
    expect(partAt(f, 599)).toBeUndefined()
    expect(partAt(f, 1200)).toBeUndefined()
    expect(partAt(f, -1)).toBeUndefined()
  })

  it('duplicate exon rows count once, so they make no empty intron', () => {
    const f = transcript({ children: [exon(600, 800), exon(600, 800), exon(900, 1200)] })
    expect(partAt(f, 700)).toEqual({ part: 'exon', start: 600, end: 800 })
    expect(partAt(f, 850)).toEqual({ part: 'intron', start: 800, end: 900 })
  })

  it('ignores CDS, UTR and other children', () => {
    const f = transcript({
      children: [
        { type: 'CDS', start: 650, end: 780 },
        { type: 'five_prime_UTR', start: 600, end: 650 },
        exon(600, 800),
        { type: undefined, start: 810, end: 890 },
        { type: 42, start: 810, end: 890 },
        exon(900, 1200),
      ],
    })
    expect(partAt(f, 700)).toEqual({ part: 'exon', start: 600, end: 800 })
    expect(partAt(f, 850)).toEqual({ part: 'intron', start: 800, end: 900 })
  })

  it('a feature with no exon children has no parts', () => {
    expect(partAt(transcript({ children: [{ type: 'CDS', start: 600, end: 800 }] }), 700)).toBeUndefined()
    expect(partAt(transcript({ children: [] }), 700)).toBeUndefined()
  })

  it('three exons give two introns', () => {
    const f = transcript({ children: [exon(0, 10), exon(20, 30), exon(40, 50)] })
    expect(partAt(f, 15)).toEqual({ part: 'intron', start: 10, end: 20 })
    expect(partAt(f, 35)).toEqual({ part: 'intron', start: 30, end: 40 })
  })
})

describe('partAt with overlapping exons', () => {
  it('has an intron only where the next exon starts after the previous one ends', () => {
    // [0,50) and [30,80) overlap; [100,120) follows with a gap after the second.
    const f = transcript({ children: [exon(0, 50), exon(30, 80), exon(100, 120)] })
    expect(partAt(f, 40)).toEqual({ part: 'exon', start: 0, end: 50 })
    expect(partAt(f, 60)).toEqual({ part: 'exon', start: 30, end: 80 })
    expect(partAt(f, 90)).toEqual({ part: 'intron', start: 80, end: 100 })
    expect(partAt(f, 120)).toBeUndefined()
  })

  it('a long exon covering a later one leaves no intron inside it (exons are checked first)', () => {
    const f = transcript({ children: [exon(0, 100), exon(10, 20), exon(150, 200)] })
    expect(partAt(f, 15)).toEqual({ part: 'exon', start: 0, end: 100 })
    expect(partAt(f, 50)).toEqual({ part: 'exon', start: 0, end: 100 })
    // Consecutive pairs only: [0,100)->[10,20) overlaps, [10,20)->[150,200) gives the gap 20..150, but 50 is in an exon.
    expect(partAt(f, 120)).toEqual({ part: 'intron', start: 20, end: 150 })
  })
})

describe('featureItems', () => {
  it('a transcript with a hit offers the part first, then the transcript with its own span', () => {
    expect(featureItems(transcript(), 700)).toEqual([
      { label: 'Comment on this exon', featureId: 'rna-XM_900001.1', part: 'exon', start: 600, end: 800 },
      { label: 'Comment on this transcript', featureId: 'rna-XM_900001.1', part: 'transcript', start: 600, end: 1200 },
    ])
  })

  it('an intron hit gives the intron span', () => {
    expect(featureItems(transcript(), 850).map((i) => [i.label, i.part, i.start, i.end])).toEqual([
      ['Comment on this intron', 'intron', 800, 900],
      ['Comment on this transcript', 'transcript', 600, 1200],
    ])
  })

  it('a transcript with no hit, or no click point, offers only the transcript', () => {
    expect(featureItems(transcript(), 5000).map((i) => i.part)).toEqual(['transcript'])
    expect(featureItems(transcript(), undefined).map((i) => i.part)).toEqual(['transcript'])
  })

  it('a top-level feature offers the gene first, then the part under the click', () => {
    const gene = transcript({ id: 'gene-orxA', hasParent: false, start: 500, end: 1300 })
    expect(featureItems(gene, 700).map((i) => [i.label, i.part, i.start, i.end])).toEqual([
      ['Comment on this gene', 'gene', 500, 1300],
      ['Comment on this exon', 'exon', 600, 800],
    ])
  })

  it('a top-level feature with no exons, or no hit, offers only the gene', () => {
    const gene = transcript({ id: 'gene-orxA', hasParent: false, children: [] })
    expect(featureItems(gene, 700).map((i) => i.part)).toEqual(['gene'])
    expect(featureItems({ ...gene, children: [exon(600, 800)] }, 5000).map((i) => i.part)).toEqual(['gene'])
    expect(featureItems({ ...gene, children: [exon(600, 800)] }, undefined).map((i) => i.part)).toEqual(['gene'])
  })

  it.each([
    ['missing', undefined],
    ['null', null],
    ['a number', 12],
    ['an object', { a: 1 }],
    ['an array', ['x']],
    ['empty', ''],
    ['a space inside', 'rna XM_1'],
    ['a leading space', ' rna'],
    ['a newline', 'a\nb'],
    ['a tab', 'a\tb'],
    ['non-ASCII', 'gène'],
    ['a DEL character', 'a\x7fb'],
    ['too long', 'x'.repeat(256)],
  ])('no items when the id is %s', (_name, id) => {
    expect(featureItems(transcript({ id }), 700)).toEqual([])
    expect(featureItems(transcript({ id, hasParent: false }), undefined)).toEqual([])
  })

  it('an id of exactly 255 printable characters is fine, and so is punctuation', () => {
    expect(featureItems(transcript({ id: 'x'.repeat(255) }), undefined)).toHaveLength(1)
    expect(featureItems(transcript({ id: '~!"#' }), undefined)[0]?.featureId).toBe('~!"#')
  })

  it('an unstranded host offers no exon or intron, but still the transcript', () => {
    for (const strand of [0, undefined, null, '+', '1']) {
      expect(featureItems(transcript({ strand }), 700).map((i) => i.part)).toEqual(['transcript'])
    }
    expect(featureItems(transcript({ strand: -1 }), 700).map((i) => i.part)).toEqual(['exon', 'transcript'])
  })

  it('an unstranded top-level feature with exons offers only the gene', () => {
    const gene = transcript({ id: 'g', hasParent: false, type: 'gene', strand: 0 })
    expect(featureItems(gene, 700).map((i) => i.part)).toEqual(['gene'])
  })

  it.each(['CDS', 'five_prime_UTR', 'exon'])(
    'a child feature of type %s (a parent, no exon children) has no transcript item',
    (type) => {
      expect(featureItems(transcript({ type, children: [] }), 700)).toEqual([])
      expect(featureItems(transcript({ type, children: [{ type: 'CDS', start: 600, end: 800 }] }), 700)).toEqual([])
    },
  )

  it.each(['CDS', 'region', 'cDNA_match', 'EST_match', 'match', 'match_part', 'protein_match'])(
    'a top-level %s has no gene item',
    (type) => {
      expect(featureItems(transcript({ type, hasParent: false, children: [] }), undefined)).toEqual([])
    },
  )

  it.each(['gene', 'pseudogene', 'ncRNA_gene', 'mRNA', 'lnc_RNA', undefined, 5])(
    'a top-level %s feature still gets the gene item',
    (type) => {
      expect(featureItems(transcript({ type, hasParent: false, children: [] }), undefined).map((i) => i.part)).toEqual([
        'gene',
      ])
    },
  )

  it('overlapping exons: the intron only in a real gap, an exon inside an overlap', () => {
    const f = transcript({ children: [exon(600, 800), exon(700, 900), exon(1000, 1100)] })
    expect(featureItems(f, 750).map((i) => i.part)).toEqual(['exon', 'transcript'])
    expect(featureItems(f, 950).map((i) => [i.part, i.start, i.end])).toEqual([
      ['intron', 900, 1000],
      ['transcript', 600, 1200],
    ])
  })
})
