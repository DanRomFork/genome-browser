import type { JBrowseConfig } from '../api/catalog'
import { LinearGenomeView, useViewState } from './jbrowse'
import type { Region } from './location'
import { viewOptions } from './viewOptions'

/** The lazy chunk. `initialLocation` is read once; the view owns its location afterwards. */
export default function GenomeView({ config, initialLocation }: { config: JBrowseConfig; initialLocation: Region }) {
  const viewState = useViewState(viewOptions(config, initialLocation))
  return <LinearGenomeView viewState={viewState} />
}
