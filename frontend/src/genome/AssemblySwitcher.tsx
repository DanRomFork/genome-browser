import { useId } from 'react'
import type { Assembly } from '../api/catalog'

type Sequence = Assembly['sequences'][number]

const ASCII = /^[\x20-\x7E]+$/

// RefSeq chromosome accessions; scaffolds (NW_ and the like) stay reachable through the location box.
function chromosomes(sequences: Sequence[]): Sequence[] {
  return sequences.filter((s) => s.name.startsWith('NC_'))
}

function chromosomeLabel(s: Sequence): string {
  const alias = s.aliases[0] as string | undefined
  return alias !== undefined && alias !== s.name && ASCII.test(alias) ? `${s.name} (${alias})` : s.name
}

// Native selects: keyboard and screen-reader support come with them. They stay enabled with one
// option (a disabled select leaves the tab order and is often skipped by screen readers).
export function AssemblySwitcher(props: {
  assemblies: Assembly[]
  current: string
  onSelect: (accession: string) => void
  /** The current assembly's sequences and the reference name in view; the Chromosome list is hidden without NC_ ones. */
  sequences: Sequence[]
  viewRefName: string
  onSelectChromosome: (sequence: Sequence) => void
}) {
  const id = useId()
  const chromosomeId = useId()
  const list = chromosomes(props.sequences)
  const inView = list.some((s) => s.name === props.viewRefName)
  return (
    <p>
      <label htmlFor={id}>Genome </label>
      <select
        id={id}
        value={props.current}
        onChange={(e) => {
          props.onSelect(e.target.value)
        }}
      >
        {props.assemblies.map((a) => (
          <option key={a.accession} value={a.accession}>
            {`${a.organism.scientific_name} ${a.name} (${a.accession})`}
          </option>
        ))}
      </select>
      {list.length > 0 && (
        <>
          {' '}
          <label htmlFor={chromosomeId}>Chromosome </label>
          <select
            id={chromosomeId}
            value={inView ? props.viewRefName : ''}
            onChange={(e) => {
              const picked = list.find((s) => s.name === e.target.value)
              if (picked) props.onSelectChromosome(picked)
            }}
          >
            {!inView && (
              <option value="" disabled>
                Other sequence
              </option>
            )}
            {list.map((s) => (
              <option key={s.name} value={s.name}>
                {chromosomeLabel(s)}
              </option>
            ))}
          </select>
        </>
      )}
    </p>
  )
}
