import { useEffect, useId, useRef, useState, type SubmitEvent } from 'react'
import { Link, useLocation } from 'react-router'
import { signInPath } from '../account/paths'
import { useSession } from '../account/SessionContext'
import { useSessionEnded } from '../account/useSessionEnded'
import { useSubmitting } from '../account/useSubmitting'
import { useApi } from '../api/ApiContext'
import { ApiFailure } from '../api/errors'
import { useComments } from './CommentsContext'
import { keepReply, takeReply } from './draftStore'
import { commentFailureMessage, REPLY_REMOVED } from './messages'
import { commentBodyProblem } from './rules'

/** The reply area under a thread's comments. User text and server messages are rendered as text only. */
export function ReplyForm({
  threadId,
  accession,
  threadStatus,
  report,
  onUnauthorized,
}: {
  threadId: string
  accession: string
  /** The thread's fetch state: after a 410 on posting, a thread that loads again means the reply itself was removed. */
  threadStatus: 'loading' | 'ok' | 'error'
  /** Tells the thread view the typed text and id, so a 401 elsewhere in the thread can keep them. */
  report: (reply: { body: string; id: string }) => void
  /** A 401 on posting, after the reply is kept: the thread view keeps anything else it holds. */
  onUnauthorized: () => void
}) {
  const { comments } = useApi()
  const { state: session } = useSession()
  const sessionEnded = useSessionEnded()
  const { refresh } = useComments()
  const location = useLocation()
  const here = location.pathname + location.search
  const { submitting, guard } = useSubmitting()
  const [body, setBody] = useState('')
  const [problem, setProblem] = useState<string | undefined>(undefined)
  const [error, setError] = useState<string | undefined>(undefined)
  const [failures, setFailures] = useState(0)
  // The client comment id: re-sent while the text is unchanged; after a failed attempt the next edit gets a new one.
  const id = useRef<string>(crypto.randomUUID())
  const failed = useRef(false)
  const [awaitingThread, setAwaitingThread] = useState(false)
  const refetching = useRef(false)
  const focusAfterPost = useRef(false)
  const restored = useRef(false)
  const mounted = useRef(false)
  const textarea = useRef<HTMLTextAreaElement>(null)
  const alert = useRef<HTMLDivElement>(null)
  const fieldId = useId()
  const signedIn = session.status === 'signedIn'

  useEffect(() => {
    mounted.current = true
    return () => {
      mounted.current = false
    }
  }, [])
  // Back from a forced sign-in: the kept text returns. A guard, because take removes it and StrictMode runs effects twice.
  useEffect(() => {
    if (!signedIn || restored.current) return
    restored.current = true
    const kept = takeReply(accession, threadId)
    if (kept) {
      id.current = kept.id
      // eslint-disable-next-line react-hooks/set-state-in-effect -- a one-off restore from sessionStorage, see above
      setBody(kept.body)
    }
  }, [signedIn, accession, threadId])
  useEffect(() => {
    report({ body, id: id.current })
  })
  // A 410 means the thread is gone or this reply was removed. The refetch tells which: a gone thread replaces this form,
  // a thread that is still there means the reply was posted (a replay) and then removed.
  useEffect(() => {
    if (!awaitingThread) return
    if (threadStatus === 'loading') refetching.current = true
    else if (refetching.current && threadStatus === 'ok') {
      refetching.current = false
      setAwaitingThread(false)
      setBody('')
      id.current = crypto.randomUUID()
      failed.current = false
      setError(REPLY_REMOVED)
      setFailures((n) => n + 1)
    }
  }, [awaitingThread, threadStatus])
  useEffect(() => {
    if (!submitting && focusAfterPost.current) {
      focusAfterPost.current = false
      textarea.current?.focus()
    }
  }, [submitting])
  // After a failed post the textarea was disabled, so focus moves to the message.
  useEffect(() => {
    if (failures > 0) alert.current?.focus()
  }, [failures])

  if (session.status === 'loading') return null
  if (!signedIn) {
    return (
      <p className="reply-signin">
        <Link to={signInPath(here)}>Sign in to reply</Link>
      </p>
    )
  }

  function submit(event: SubmitEvent<HTMLFormElement>) {
    event.preventDefault()
    const found = commentBodyProblem(body)
    setProblem(found)
    setError(undefined)
    if (found !== undefined) {
      textarea.current?.focus()
      return
    }
    void guard(async () => {
      try {
        await comments.reply(threadId, id.current, body)
        if (mounted.current) {
          setBody('')
          id.current = crypto.randomUUID()
          failed.current = false
          focusAfterPost.current = true
        }
        refresh()
      } catch (e) {
        if (e instanceof ApiFailure && e.status === 401) {
          keepReply({ accession, threadId, id: id.current, body })
          onUnauthorized()
          sessionEnded(here)
          return
        }
        if (!mounted.current) return
        const status = e instanceof ApiFailure ? e.status : undefined
        if (status === 410) {
          setAwaitingThread(true)
          refresh()
          return
        }
        if (status === 409) {
          id.current = crypto.randomUUID()
          failed.current = false
        } else {
          failed.current = true
        }
        setError(commentFailureMessage(e, 'reply'))
        setFailures((n) => n + 1)
        if (status === 404) refresh()
      }
    })
  }

  return (
    <form className="reply-form" noValidate onSubmit={submit} aria-busy={submitting}>
      {error !== undefined && (
        <div role="alert" tabIndex={-1} ref={alert} className="form-alert">
          {error}
        </div>
      )}
      <div className="field">
        <label htmlFor={fieldId}>Reply</label>
        <textarea
          id={fieldId}
          name="body"
          ref={textarea}
          rows={4}
          value={body}
          disabled={submitting}
          aria-invalid={problem !== undefined ? true : undefined}
          aria-describedby={problem !== undefined ? `${fieldId}-error` : undefined}
          onChange={(e) => {
            setProblem(undefined)
            setBody(e.target.value)
            if (failed.current) {
              failed.current = false
              id.current = crypto.randomUUID()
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
          Reply
        </button>
      </p>
    </form>
  )
}
