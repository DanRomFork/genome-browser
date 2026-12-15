import { useRef } from 'react'
import { useSession } from '../account/SessionContext'
import { InViewList } from './InViewList'
import { ThreadView } from './ThreadView'
import type { Region } from '../genome/location'

/** The comments column of the genome view: the open thread, or the comments in view. */
export function CommentsPanel({
  threadId,
  accession,
  region,
  focusHeading,
  onFocused,
  onOpenThread,
  onClose,
  onShow,
}: {
  threadId: string | undefined
  accession: string
  /** The settled visible region, for the in-view list. */
  region: Region
  focusHeading: boolean
  onFocused: () => void
  onOpenThread: (id: string) => void
  onClose: () => void
  onShow: (region: Region) => void
}) {
  const title = useRef<HTMLHeadingElement>(null)
  // Who is reading. The thread is loaded again when this changes (sign-in, sign-out, a session ending), because
  // `mine` depends on it. Loading, anonymous and unknown all read as anonymous, so an anonymous page load fetches once.
  const { state: session } = useSession()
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
        if (e.key === 'Escape' && threadId !== undefined) close()
      }}
    >
      <h3 id="comments-panel-title" ref={title} tabIndex={-1}>
        Comments
      </h3>
      {threadId === undefined ? (
        <InViewList accession={accession} region={region} onOpen={onOpenThread} />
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
