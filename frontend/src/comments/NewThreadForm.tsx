import { useEffect, useId, useRef, useState, type RefObject, type SubmitEvent } from 'react'
import { Link, useLocation } from 'react-router'
import { signInPath } from '../account/paths'
import { useSession } from '../account/SessionContext'
import { useSessionEnded } from '../account/useSessionEnded'
import { useSubmitting } from '../account/useSubmitting'
import { useApi } from '../api/ApiContext'
import type { NewThreadInput } from '../api/comments'
import { ApiFailure } from '../api/errors'
import type { components } from '../api/schema'
import { displayLocation, findSequence, resolveFields, type FieldName, type Region } from '../genome/location'
import { chromosomeLabel, chromosomes, otherSequences } from '../genome/sequenceLabels'
import { useComments } from './CommentsContext'
import { keep, type Draft } from './draftStore'
import { commentFailureMessage } from './messages'
import { commentBodyProblem } from './rules'

type Sequence = components['schemas']['Sequence']

const FIELDS: FieldName[] = ['sequence', 'start', 'end']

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

function PositionField({
  name,
  label,
  id,
  value,
  problem,
  disabled,
  inputRef,
  onEdit,
}: {
  name: 'start' | 'end'
  label: string
  id: string
  value: string
  problem: string | undefined
  disabled: boolean
  inputRef: RefObject<HTMLInputElement | null>
  onEdit: (name: FieldName, value: string) => void
}) {
  return (
    <div className="field range-field-position">
      <label htmlFor={id}>{label}</label>
      <input
        id={id}
        name={name}
        type="text"
        inputMode="numeric"
        ref={inputRef}
        value={value}
        disabled={disabled}
        autoComplete="off"
        spellCheck={false}
        aria-invalid={problem !== undefined ? true : undefined}
        aria-describedby={problem !== undefined ? `${id}-error` : undefined}
        onChange={(e) => {
          onEdit(name, e.target.value)
        }}
      />
      {problem !== undefined && (
        <div id={`${id}-error`} className="field-error">
          {problem}
        </div>
      )}
    </div>
  )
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
  const [fieldProblems, setFieldProblems] = useState<Partial<Record<FieldName, string>>>({})
  const textarea = useRef<HTMLTextAreaElement>(null)
  const sequenceInput = useRef<HTMLSelectElement>(null)
  const startInput = useRef<HTMLInputElement>(null)
  const endInput = useRef<HTMLInputElement>(null)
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
    if (sequenceInput.current && draft.sequence === '') sequenceInput.current.focus()
    else textarea.current?.focus()
    // Only when the form first becomes usable: later edits must not move focus.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [signedIn])
  // After a failed post the textarea and buttons were disabled, so focus moves to the message.
  useEffect(() => {
    if (failures > 0) alert.current?.focus()
  }, [failures])
  const { target } = draft
  const typed = target.kind === 'range' ? resolveFields(draft.sequence, draft.start, draft.end, sequences) : undefined
  // A feature's region is locked; a range's is whatever the Sequence, Start and End fields resolve to.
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

  const chromosomeList = chromosomes(sequences)
  const otherList = otherSequences(sequences)
  // The same lookup as resolveFields, so the select shows the sequence a post would go to.
  const named = findSequence(draft.sequence, sequences)
  const selected = named?.name ?? ''

  function edit(name: FieldName, value: string) {
    // Start and End are checked against each other (start after end), so editing either clears both.
    setFieldProblems((prev) =>
      name === 'sequence' ? { ...prev, sequence: undefined } : { ...prev, start: undefined, end: undefined },
    )
    // A different location is a different request: the server answers 409 to one id with two anchors.
    if (failed.current) {
      failed.current = false
      updateDraft({ [name]: value, id: crypto.randomUUID() })
    } else {
      updateDraft({ [name]: value })
    }
  }

  function submit(event: SubmitEvent<HTMLFormElement>) {
    event.preventDefault()
    const found = commentBodyProblem(draft.body)
    setProblem(found)
    setFieldProblems(typed?.problems ?? {})
    setError(undefined)
    if (typed?.problems !== undefined) {
      const first = FIELDS.find((name) => typed.problems[name] !== undefined)
      if (first) ({ sequence: sequenceInput, start: startInput, end: endInput })[first].current?.focus()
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
        <div className="range-fields">
          <div className="field range-field-sequence">
            <label htmlFor={`${fieldId}-sequence`}>Sequence</label>
            <select
              id={`${fieldId}-sequence`}
              name="sequence"
              ref={sequenceInput}
              value={selected}
              disabled={submitting}
              aria-invalid={fieldProblems.sequence !== undefined ? true : undefined}
              aria-describedby={fieldProblems.sequence !== undefined ? `${fieldId}-sequence-error` : undefined}
              onChange={(e) => {
                edit('sequence', e.target.value)
              }}
            >
              {selected === '' && (
                <option value="" disabled>
                  Choose a sequence
                </option>
              )}
              {chromosomeList.map((s) => (
                <option key={s.name} value={s.name}>
                  {chromosomeLabel(s)}
                </option>
              ))}
              {otherList.length > 0 && (
                <optgroup label="Other sequences">
                  {otherList.map((s) => (
                    <option key={s.name} value={s.name}>
                      {chromosomeLabel(s)}
                    </option>
                  ))}
                </optgroup>
              )}
            </select>
            {fieldProblems.sequence !== undefined && (
              <div id={`${fieldId}-sequence-error`} className="field-error">
                {fieldProblems.sequence}
              </div>
            )}
          </div>
          <PositionField
            name="start"
            label="Start"
            id={`${fieldId}-start`}
            value={draft.start}
            problem={fieldProblems.start}
            disabled={submitting}
            inputRef={startInput}
            onEdit={edit}
          />
          <PositionField
            name="end"
            label="End"
            id={`${fieldId}-end`}
            value={draft.end}
            problem={fieldProblems.end}
            disabled={submitting}
            inputRef={endInput}
            onEdit={edit}
          />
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
