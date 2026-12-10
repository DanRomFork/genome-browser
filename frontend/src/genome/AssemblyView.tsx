import type { Assembly } from '../api/catalog'
import { formatLocation, type Region } from './location'

/** Placeholder until F1.1c renders the JBrowse view here. */
export function AssemblyView({ assembly, initialLocation }: { assembly: Assembly; initialLocation: Region }) {
  return (
    <p>
      {assembly.accession} at {formatLocation(initialLocation)}
    </p>
  )
}
