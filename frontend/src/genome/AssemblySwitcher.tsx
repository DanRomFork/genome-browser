import { useId } from 'react'
import type { Assembly } from '../api/catalog'

// A native select: keyboard and screen-reader support come with it. It stays enabled with one
// option (a disabled select leaves the tab order and is often skipped by screen readers).
export function AssemblySwitcher(props: {
  assemblies: Assembly[]
  current: string
  onSelect: (accession: string) => void
}) {
  const id = useId()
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
    </p>
  )
}
