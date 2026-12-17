import type { components } from '../api/schema'

type Sequence = components['schemas']['Sequence']

const ASCII = /^[\x20-\x7E]+$/

// RefSeq chromosome accessions; scaffolds (NW_ and the like) are the "other" sequences.
export function chromosomes(sequences: Sequence[]): Sequence[] {
  return sequences.filter((s) => s.name.startsWith('NC_'))
}

export function otherSequences(sequences: Sequence[]): Sequence[] {
  return sequences.filter((s) => !s.name.startsWith('NC_'))
}

export function chromosomeLabel(s: Sequence): string {
  const alias = s.aliases[0] as string | undefined
  return alias !== undefined && alias !== s.name && ASCII.test(alias) ? `${s.name} (${alias})` : s.name
}
