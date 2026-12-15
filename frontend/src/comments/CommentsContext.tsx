/* eslint-disable react-refresh/only-export-components -- the provider and its hook belong together */
import { createContext, useCallback, useContext, useEffect, useMemo, useRef, useState, type ReactNode } from 'react'
import type { DraftTarget } from './bridge'
import { take, type Draft } from './draftStore'
import { strip } from '../account/rules'

export interface CommentsControl {
  /** The comment being written, in memory; sessionStorage holds it only around sign-in (draftStore). */
  draft: Draft | undefined
  /** Shown by the form when a start was refused. */
  draftNotice: string | undefined
  /** Replaces an empty draft; a non-empty one stays, with a notice. */
  startDraft: (target: DraftTarget) => void
  /** The typed text, or a new id after a failed post. */
  updateDraft: (patch: { body?: string; id?: string }) => void
  cancelDraft: () => void
  // F3.4b adds refresh(), markersVersion and threadVersion here; F3.6 adds hovered if it needs it.
}

const CommentsContext = createContext<CommentsControl | undefined>(undefined)

export function CommentsProvider({ accession, children }: { accession: string; children: ReactNode }): ReactNode {
  const [draft, setDraft] = useState<Draft | undefined>(undefined)
  const [draftNotice, setDraftNotice] = useState<string | undefined>(undefined)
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
      setDraft({ accession, target, id: crypto.randomUUID(), body: '' })
    },
    [accession, draft],
  )
  const updateDraft = useCallback((patch: { body?: string; id?: string }) => {
    setDraftNotice(undefined)
    setDraft((prev) => (prev === undefined ? prev : { ...prev, ...patch }))
  }, [])
  const cancelDraft = useCallback(() => {
    setDraftNotice(undefined)
    setDraft(undefined)
  }, [])

  const value = useMemo(
    () => ({ draft, draftNotice, startDraft, updateDraft, cancelDraft }),
    [draft, draftNotice, startDraft, updateDraft, cancelDraft],
  )
  return <CommentsContext value={value}>{children}</CommentsContext>
}

export function useComments(): CommentsControl {
  const comments = useContext(CommentsContext)
  if (!comments) throw new Error('useComments must be used inside a CommentsProvider')
  return comments
}
