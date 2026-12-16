import { useRef, useState } from 'react'
import { useSession } from '../account/SessionContext'
import { AllThreadsList } from './AllThreadsList'
import { useComments } from './CommentsContext'
import { InViewList } from './InViewList'
import { NewThreadForm } from './NewThreadForm'
import { ThreadView } from './ThreadView'
import type { components } from '../api/schema'
import type { Region } from '../genome/location'

/** The comments column of the genome view: the draft being written, the open thread, or the comments in view. */
export function CommentsPanel({
  threadId,
  accession,
  sequences,
  region,
  focusHeading,
  onFocused,
  onOpenThread,
  onClose,
  onShow,
}: {
  threadId: string | undefined
  accession: string
  sequences: components['schemas']['Sequence'][]
  /** The settled visible region, for the in-view list. */
  region: Region
  focusHeading: boolean
  onFocused: () => void
  onOpenThread: (id: string) => void
  onClose: () => void
  onShow: (region: Region) => void
}) {
  const title = useRef<HTMLHeadingElement>(null)
  const [view, setView] = useState<'in-view' | 'all'>('in-view')
  // Who is reading. The thread is loaded again when this changes (sign-in, sign-out, a session ending), because
  // `mine` depends on it. Loading, anonymous and unknown all read as anonymous, so an anonymous page load fetches once.
  const { state: session } = useSession()
  const { draft, startDraft } = useComments()
  const viewer = session.status === 'signedIn' ? session.me.email : ''
  // The focused Close button unmounts with the thread: keep focus in the panel.
  const close = () => {
    title.current?.focus()
    onClose()
  }
  return (
    <aside
      className="comments-panel"
      aria-labelledby="comments-panel-title"
      onKeyDown={(e) => {
        if (e.key === 'Escape' && threadId !== undefined && draft === undefined) close()
      }}
    >
      <h3 id="comments-panel-title" ref={title} tabIndex={-1}>
        Comments
      </h3>
      {draft === undefined && (
        <p>
          <button
            type="button"
            onClick={() => {
              startDraft({ kind: 'range' })
            }}
          >
            New comment…
          </button>
        </p>
      )}
      {draft !== undefined ? (
        <NewThreadForm
          // A new draft (another target) gets a fresh form: no errors or failure state carried over. Not keyed on the
          // id, which changes when the text is edited after a failure.
          key={JSON.stringify(draft.target)}
          draft={draft}
          sequences={sequences}
          threadWaiting={threadId !== undefined}
          onOpenThread={onOpenThread}
        />
      ) : threadId === undefined ? (
        <>
          <div role="group" aria-label="Comments to list">
            <button
              type="button"
              aria-pressed={view === 'in-view'}
              onClick={() => {
                setView('in-view')
              }}
            >
              In view
            </button>
            <button
              type="button"
              aria-pressed={view === 'all'}
              onClick={() => {
                setView('all')
              }}
            >
              All comments
            </button>
          </div>
          {view === 'all' ? (
            <AllThreadsList accession={accession} onOpen={onOpenThread} />
          ) : (
            <InViewList accession={accession} region={region} onOpen={onOpenThread} />
          )}
        </>
      ) : (
        <ThreadView
          key={`${threadId} ${viewer}`}
          threadId={threadId}
          accession={accession}
          focusHeading={focusHeading}
          onFocused={onFocused}
          onClose={close}
          onShow={onShow}
        />
      )}
    </aside>
  )
}
