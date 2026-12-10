import * as jbrowse from '@jbrowse/react-linear-genome-view2'
import type { ComponentType } from 'react'
import type { ViewOptions } from './viewOptions'

// The inferred types of these two JBrowse exports (generated MST model types) lint as error-typed values under
// typescript-eslint strict-type-checked (no-unsafe-assignment), so they are cast once to the narrow shape used here.
/** Opaque JBrowse view state. */
export type ViewState = unknown
export const useViewState = jbrowse.useCreateViewState as unknown as (options: ViewOptions) => ViewState
export const LinearGenomeView = jbrowse.JBrowseLinearGenomeView as unknown as ComponentType<{ viewState: ViewState }>
