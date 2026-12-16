import { useEffect, useId, useRef, useState, type SubmitEvent } from 'react'
import { Link, useLocation } from 'react-router'
import { signInPath } from '../account/paths'
import { useSession } from '../account/SessionContext'
import { useSessionEnded } from '../account/useSessionEnded'
import { useSubmitting } from '../account/useSubmitting'
import { useApi } from '../api/ApiContext'
import type { NewThreadInput } from '../api/comments'
import { ApiFailure } from '../api/errors'
import { displayLocation } from '../genome/location'
import { useComments } from './CommentsContext'
import { keep, type Draft } from './draftStore'
import { commentFailureMessage } from './messages'
import { commentBodyProblem } from './rules'

function newThreadInput(draft: Draft): NewThreadInput {
  const { target } = draft
  return {
    assembly: draft.accession,
    sequence: target.region.refName,
    start: target.region.start,
    end: target.region.end,
    body: draft.body,
    ...(target.kind === 'feature' && { featureContext: target.claim }),
  }
}

/** The panel's new-thread form. User text and server messages are rendered as text only. */
export function NewThreadForm({
  draft,
  threadWaiting = false,
  onOpenThread,
}: {
  draft: Draft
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
  const textarea = useRef<HTMLTextAreaElement>(null)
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
    if (signedIn) textarea.current?.focus()
  }, [signedIn])
  // After a failed post the textarea and buttons were disabled, so focus moves to the message.
  useEffect(() => {
    if (failures > 0) alert.current?.focus()
  }, [failures])
  const heading = `Comment on ${displayLocation(draft.target.region)}`

  const { target } = draft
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
    setError(undefined)
    if (found !== undefined) {
      textarea.current?.focus()
      return
    }
    void guard(async () => {
      try {
        const thread = await comments.createThread(draft.id, newThreadInput(draft))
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
