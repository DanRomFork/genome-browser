/* eslint-disable react-refresh/only-export-components -- the provider and its hook belong together */
import { createContext, useCallback, useContext, useEffect, useMemo, useRef, useState, type ReactNode } from 'react'
import type { DraftTarget } from './bridge'
import { take, type Draft } from './draftStore'
import { displayPosition } from '../genome/location'
import { strip } from '../account/rules'
import { reloadTrack, type ViewState } from '../genome/jbrowse'
import { COMMENTS_TRACK_ID } from '../genome/viewOptions'
import type { SummaryCache } from './markers'

export interface CommentsControl {
  /** The comment being written, in memory; sessionStorage holds it only around sign-in (draftStore). */
  draft: Draft | undefined
  /** Shown by the form when a start was refused. */
  draftNotice: string | undefined
  /** Replaces an empty draft; a non-empty one stays, with a notice. */
  startDraft: (target: DraftTarget) => void
  /** The typed text, or a new id after a failed post. */
  updateDraft: (patch: Partial<Pick<Draft, 'body' | 'sequence' | 'start' | 'end' | 'id'>>) => void
  cancelDraft: () => void
  /** After any write: forget cached previews, reload the marker track, and make the in-view list and thread refetch. */
  refresh: () => void
  markersVersion: number
  threadVersion: number
}

const CommentsContext = createContext<CommentsControl | undefined>(undefined)

export function CommentsProvider({
  accession,
  viewState,
  summaries,
  children,
}: {
  accession: string
  viewState: ViewState
  summaries: SummaryCache
  children: ReactNode
}): ReactNode {
  const [draft, setDraft] = useState<Draft | undefined>(undefined)
  const [draftNotice, setDraftNotice] = useState<string | undefined>(undefined)
  const [markersVersion, setMarkersVersion] = useState(0)
  const [threadVersion, setThreadVersion] = useState(0)
  const restored = useRef(false)

  // Back from sign-in: a draft kept for this assembly returns. In an effect with a guard, because take() removes it and
  // StrictMode runs initialisers and effects twice.
  useEffect(() => {
    if (restored.current) return
    restored.current = true
    const kept = take(accession)
    // eslint-disable-next-line react-hooks/set-state-in-effect -- a one-off restore from sessionStorage, see above
    if (kept) setDraft(kept)
  }, [accession])

  const startDraft = useCallback(
    (target: DraftTarget) => {
      if (draft !== undefined && strip(draft.body) !== '') {
        setDraftNotice('Post or cancel your comment first.')
        return
      }
      setDraftNotice(undefined)
      const region = target.kind === 'range' ? target.region : undefined
      const fields = region
        ? { sequence: region.refName, start: displayPosition(region.start + 1), end: displayPosition(region.end) }
        : { sequence: '', start: '', end: '' }
      setDraft({ accession, target, id: crypto.randomUUID(), body: '', ...fields })
    },
    [accession, draft],
  )
  const updateDraft = useCallback((patch: Partial<Pick<Draft, 'body' | 'sequence' | 'start' | 'end' | 'id'>>) => {
    setDraftNotice(undefined)
    setDraft((prev) => (prev === undefined ? prev : { ...prev, ...patch }))
  }, [])
  const cancelDraft = useCallback(() => {
    setDraftNotice(undefined)
    setDraft(undefined)
  }, [])

  // StrictMode-safe: true in the effect body, false in the cleanup.
  const mounted = useRef(false)
  useEffect(() => {
    mounted.current = true
    return () => {
      mounted.current = false
    }
  }, [])
  const refresh = useCallback(() => {
    summaries.clear()
    // A post that resolves after the view was released must not refetch blocks of a dropped view state.
    if (!mounted.current) return
    reloadTrack(viewState, COMMENTS_TRACK_ID)
    setMarkersVersion((n) => n + 1)
    setThreadVersion((n) => n + 1)
  }, [summaries, viewState])

  const value = useMemo(
    () => ({
      draft,
      draftNotice,
      startDraft,
      updateDraft,
      cancelDraft,
      refresh,
      markersVersion,
      threadVersion,
    }),
    [draft, draftNotice, startDraft, updateDraft, cancelDraft, refresh, markersVersion, threadVersion],
  )
  return <CommentsContext value={value}>{children}</CommentsContext>
}

export function useComments(): CommentsControl {
  const comments = useContext(CommentsContext)
  if (!comments) throw new Error('useComments must be used inside a CommentsProvider')
  return comments
}
