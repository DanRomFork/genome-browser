import { useEffect, useId, useRef, useState, type SubmitEvent } from 'react'
import { Link, useLocation } from 'react-router'
import { signInPath } from '../account/paths'
import { useSession } from '../account/SessionContext'
import { useSessionEnded } from '../account/useSessionEnded'
import { useSubmitting } from '../account/useSubmitting'
import { useApi } from '../api/ApiContext'
import type { NewThreadInput } from '../api/comments'
import { ApiFailure } from '../api/errors'
import type { components } from '../api/schema'
import { displayLocation, resolveRange, type Region } from '../genome/location'
import { useComments } from './CommentsContext'
import { keep, type Draft } from './draftStore'
import { commentFailureMessage } from './messages'
import { commentBodyProblem } from './rules'

type Sequence = components['schemas']['Sequence']

function newThreadInput(draft: Draft, region: Region): NewThreadInput {
  const { target } = draft
  return {
    assembly: draft.accession,
    sequence: region.refName,
    start: region.start,
    end: region.end,
    body: draft.body,
    ...(target.kind === 'feature' && { featureContext: target.claim }),
  }
}

/** The panel's new-thread form. User text and server messages are rendered as text only. */
export function NewThreadForm({
  draft,
  sequences,
  threadWaiting = false,
  onOpenThread,
}: {
  draft: Draft
  sequences: Sequence[]
  /** A thread is open in the URL but hidden behind this draft. */
  threadWaiting?: boolean
  onOpenThread: (id: string) => void
}) {
  const { comments } = useApi()
  const { state: session } = useSession()
  const sessionEnded = useSessionEnded()
  const { draftNotice, updateDraft, cancelDraft, refresh } = useComments()
  const location = useLocation()
  const here = location.pathname + location.search
  const { submitting, guard } = useSubmitting()
  const [problem, setProblem] = useState<string | undefined>(undefined)
  const [error, setError] = useState<string | undefined>(undefined)
  // After a failed attempt the next edit gets a new id (the same id is only for re-sending the same content).
  const failed = useRef(false)
  const [failures, setFailures] = useState(0)
  const [locationProblem, setLocationProblem] = useState<string | undefined>(undefined)
  const textarea = useRef<HTMLTextAreaElement>(null)
  const locationInput = useRef<HTMLInputElement>(null)
  const alert = useRef<HTMLDivElement>(null)
  const mounted = useRef(false)
  const fieldId = useId()
  const signedIn = session.status === 'signedIn'

  useEffect(() => {
    mounted.current = true
    return () => {
      mounted.current = false
    }
  }, [])
  // The form is opened from JBrowse menus, where focus is on the page body.
  useEffect(() => {
    if (!signedIn) return
    if (locationInput.current && draft.location === '') locationInput.current.focus()
    else textarea.current?.focus()
    // Only when the form first becomes usable: later edits must not move focus.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [signedIn])
  // After a failed post the textarea and buttons were disabled, so focus moves to the message.
  useEffect(() => {
    if (failures > 0) alert.current?.focus()
  }, [failures])
  const { target } = draft
  const typed = target.kind === 'range' ? resolveRange(draft.location, sequences) : undefined
  // A feature's region is locked; a range's is whatever the Location field resolves to.
  const region = target.kind === 'feature' ? target.region : typed?.region
  const heading = region ? `Comment on ${displayLocation(region)}` : 'New comment'

  // The label ("exon 2 of …") is the server's, shown after posting; before that the claim is shown as given.
  const claimed =
    target.kind === 'feature'
      ? `${target.claim.part} · ${target.claim.featureId} · ${displayLocation(target.region)}`
      : undefined
  const notice = threadWaiting ? 'Post or cancel your comment to open that thread.' : draftNotice
  const header = (
    <>
      <h4>{heading}</h4>
      {claimed !== undefined && <p className="new-thread-claim">{claimed}</p>}
      {notice !== undefined && <p role="status">{notice}</p>}
    </>
  )

  if (session.status === 'loading') {
    return (
      <div className="new-thread">
        {header}
        <p role="status">Loading…</p>
      </div>
    )
  }

  if (!signedIn) {
    return (
      <div className="new-thread">
        {header}
        <p>
          <Link
            to={signInPath(here)}
            onClick={() => {
              keep(draft)
            }}
          >
            Sign in to comment
          </Link>
        </p>
        <p>
          <button type="button" onClick={cancelDraft}>
            Cancel
          </button>
        </p>
      </div>
    )
  }

  function submit(event: SubmitEvent<HTMLFormElement>) {
    event.preventDefault()
    const found = commentBodyProblem(draft.body)
    setProblem(found)
    setLocationProblem(typed?.error)
    setError(undefined)
    if (typed?.error !== undefined) {
      locationInput.current?.focus()
      return
    }
    if (found !== undefined || region === undefined) {
      textarea.current?.focus()
      return
    }
    void guard(async () => {
      try {
        const thread = await comments.createThread(draft.id, newThreadInput(draft, region))
        refresh()
        if (!mounted.current) return
        onOpenThread(thread.id)
        cancelDraft()
      } catch (e) {
        if (e instanceof ApiFailure && e.status === 401) {
          keep(draft)
          sessionEnded(here)
          return
        }
        const status = e instanceof ApiFailure ? e.status : undefined
        if (status === 409 || status === 410) {
          updateDraft({ id: crypto.randomUUID() })
          failed.current = false
        } else {
          failed.current = true
        }
        setError(commentFailureMessage(e, 'thread'))
        setFailures((n) => n + 1)
      }
    })
  }

  return (
    <form className="new-thread" noValidate onSubmit={submit} aria-busy={submitting}>
      {header}
      {error !== undefined && (
        <div role="alert" tabIndex={-1} ref={alert} className="form-alert">
          {error}
        </div>
      )}
      {target.kind === 'range' && (
        <div className="field">
          <label htmlFor={`${fieldId}-location`}>Location</label>
          <input
            id={`${fieldId}-location`}
            name="location"
            type="text"
            ref={locationInput}
            value={draft.location}
            disabled={submitting}
            autoComplete="off"
            spellCheck={false}
            placeholder="NC_000001.1:1,201..1,400"
            aria-invalid={locationProblem !== undefined ? true : undefined}
            aria-describedby={locationProblem !== undefined ? `${fieldId}-location-error` : undefined}
            onChange={(e) => {
              setLocationProblem(undefined)
              // A different location is a different request: the server answers 409 to one id with two anchors.
              if (failed.current) {
                failed.current = false
                updateDraft({ location: e.target.value, id: crypto.randomUUID() })
              } else {
                updateDraft({ location: e.target.value })
              }
            }}
          />
          {locationProblem !== undefined && (
            <div id={`${fieldId}-location-error`} className="field-error">
              {locationProblem}
            </div>
          )}
        </div>
      )}
      <div className="field">
        <label htmlFor={fieldId}>Comment</label>
        <textarea
          id={fieldId}
          name="body"
          ref={textarea}
          rows={6}
          value={draft.body}
          disabled={submitting}
          aria-invalid={problem !== undefined ? true : undefined}
          aria-describedby={problem !== undefined ? `${fieldId}-error` : undefined}
          onChange={(e) => {
            setProblem(undefined)
            if (failed.current) {
              failed.current = false
              updateDraft({ body: e.target.value, id: crypto.randomUUID() })
            } else {
              updateDraft({ body: e.target.value })
            }
          }}
        />
        {problem !== undefined && (
          <div id={`${fieldId}-error`} className="field-error">
            {problem}
          </div>
        )}
      </div>
      <p>
        <button type="submit" disabled={submitting}>
          Post
        </button>{' '}
        <button type="button" onClick={cancelDraft} disabled={submitting}>
          Cancel
        </button>
      </p>
    </form>
  )
}
