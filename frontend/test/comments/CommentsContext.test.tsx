// @vitest-environment jsdom
import { act, render, screen } from '@testing-library/react'
import { StrictMode, useEffect } from 'react'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import type { DraftTarget } from '../../src/comments/bridge'
import { CommentsProvider, useComments, type CommentsControl } from '../../src/comments/CommentsContext'
import { keep, take } from '../../src/comments/draftStore'
import { SummaryCache } from '../../src/comments/markers'
import { fakeViewState } from '../support/commentsProvider'

const ACC = 'GCF_000000001.1'
const A: DraftTarget = { kind: 'range', region: { refName: 'NC_000001.1', start: 1, end: 5 } }
const B: DraftTarget = { kind: 'range', region: { refName: 'NC_000002.1', start: 10, end: 20 } }
const NOTICE = 'Post or cancel your comment first.'

type Uuid = ReturnType<typeof crypto.randomUUID>
let counter = 0
const uuid = (n: number) => `00000000-0000-4000-8000-${String(n).padStart(12, '0')}` as Uuid

const holder: { ctl: CommentsControl | undefined } = { ctl: undefined }
const current = (): CommentsControl => {
  if (!holder.ctl) throw new Error('not mounted')
  return holder.ctl
}
function Probe() {
  const value = useComments()
  useEffect(() => {
    holder.ctl = value
  })
  return null
}

const summaries = new SummaryCache()
const reload = vi.fn()
const viewState = fakeViewState(reload)

function mount(accession = ACC, strict = false) {
  const tree = (
    <CommentsProvider accession={accession} viewState={viewState} summaries={summaries}>
      <Probe />
    </CommentsProvider>
  )
  return render(strict ? <StrictMode>{tree}</StrictMode> : tree)
}

beforeEach(() => {
  counter = 0
  reload.mockClear()
  summaries.clear()
  sessionStorage.clear()
  vi.spyOn(crypto, 'randomUUID').mockImplementation(() => uuid(++counter))
})
afterEach(() => {
  vi.restoreAllMocks()
  sessionStorage.clear()
})

describe('CommentsProvider', () => {
  it('starts with no draft and no notice', () => {
    mount()
    expect(current().draft).toBeUndefined()
    expect(current().draftNotice).toBeUndefined()
  })

  it('useComments outside a provider throws a clear error', () => {
    vi.spyOn(console, 'error').mockImplementation(() => undefined)
    expect(() => render(<Probe />)).toThrow('useComments must be used inside a CommentsProvider')
  })

  it('startDraft opens an empty draft for the assembly with a fresh id', () => {
    mount()
    act(() => {
      current().startDraft(A)
    })
    expect(current().draft).toEqual({
      accession: ACC,
      target: A,
      id: uuid(1),
      body: '',
      sequence: 'NC_000001.1',
      start: '2',
      end: '5',
    })
  })

  it('startDraft fills Sequence, Start (1-based) and End with thousands separators', () => {
    mount()
    const big: DraftTarget = { kind: 'range', region: { refName: 'NC_000001.1', start: 123_456_788, end: 123_456_789 } }
    act(() => {
      current().startDraft(big)
    })
    expect(current().draft).toMatchObject({ sequence: 'NC_000001.1', start: '123,456,789', end: '123,456,789' })
  })

  it('startDraft with a range without a region leaves the three fields empty', () => {
    mount()
    act(() => {
      current().startDraft({ kind: 'range' })
    })
    expect(current().draft).toMatchObject({ sequence: '', start: '', end: '' })
  })

  it('updateDraft changes one field and leaves the others', () => {
    mount()
    act(() => {
      current().startDraft(A)
    })
    act(() => {
      current().updateDraft({ end: '9' })
    })
    expect(current().draft).toMatchObject({ sequence: 'NC_000001.1', start: '2', end: '9' })
  })

  it('updateDraft changes the body and the id independently, leaving the rest', () => {
    mount()
    act(() => {
      current().startDraft(A)
    })
    act(() => {
      current().updateDraft({ body: 'hi' })
    })
    expect(current().draft).toEqual({
      accession: ACC,
      target: A,
      id: uuid(1),
      body: 'hi',
      sequence: 'NC_000001.1',
      start: '2',
      end: '5',
    })
    act(() => {
      current().updateDraft({ id: 'new-id' })
    })
    expect(current().draft).toEqual({
      accession: ACC,
      target: A,
      id: 'new-id',
      body: 'hi',
      sequence: 'NC_000001.1',
      start: '2',
      end: '5',
    })
    act(() => {
      current().updateDraft({ body: 'bye', id: 'x' })
    })
    expect(current().draft?.body).toBe('bye')
    expect(current().draft?.id).toBe('x')
  })

  it('updateDraft without a draft does nothing', () => {
    mount()
    act(() => {
      current().updateDraft({ body: 'ghost' })
    })
    expect(current().draft).toBeUndefined()
  })

  it('a non-empty draft blocks startDraft: it stays, with the notice', () => {
    mount()
    act(() => {
      current().startDraft(A)
    })
    act(() => {
      current().updateDraft({ body: 'writing' })
    })
    act(() => {
      current().startDraft(B)
    })
    expect(current().draft).toEqual({
      accession: ACC,
      target: A,
      id: uuid(1),
      body: 'writing',
      sequence: 'NC_000001.1',
      start: '2',
      end: '5',
    })
    expect(current().draftNotice).toBe(NOTICE)
  })

  it('updating the draft clears the notice', () => {
    mount()
    act(() => {
      current().startDraft(A)
      current().updateDraft({ body: 'writing' })
    })
    act(() => {
      current().startDraft(B)
    })
    expect(current().draftNotice).toBe(NOTICE)
    act(() => {
      current().updateDraft({ body: 'writing more' })
    })
    expect(current().draftNotice).toBeUndefined()
  })

  it.each(['', ' ', '\n\t  \r\n', ' '])('an empty draft (%j) is replaced without a notice', (body) => {
    mount()
    act(() => {
      current().startDraft(A)
    })
    act(() => {
      current().updateDraft({ body })
    })
    act(() => {
      current().startDraft(B)
    })
    expect(current().draft).toEqual({
      accession: ACC,
      target: B,
      id: uuid(2),
      body: '',
      sequence: 'NC_000002.1',
      start: '11',
      end: '20',
    })
    expect(current().draftNotice).toBeUndefined()
  })

  it('a no-break-space draft is not empty (like the server) and blocks', () => {
    mount()
    act(() => {
      current().startDraft(A)
    })
    act(() => {
      current().updateDraft({ body: ' ' })
    })
    act(() => {
      current().startDraft(B)
    })
    expect(current().draft?.target).toEqual(A)
    expect(current().draftNotice).toBe(NOTICE)
  })

  it('cancelDraft removes the draft and the notice, and a new draft can start', () => {
    mount()
    act(() => {
      current().startDraft(A)
      current().updateDraft({ body: 'w' })
    })
    act(() => {
      current().startDraft(B)
    })
    act(() => {
      current().cancelDraft()
    })
    expect(current().draft).toBeUndefined()
    expect(current().draftNotice).toBeUndefined()
    act(() => {
      current().startDraft(B)
    })
    expect(current().draft?.target).toEqual(B)
  })

  it('a successful start clears an older notice', () => {
    mount()
    act(() => {
      current().startDraft(A)
      current().updateDraft({ body: 'w' })
    })
    act(() => {
      current().startDraft(B)
    })
    act(() => {
      current().updateDraft({ body: '' })
    })
    expect(current().draftNotice).toBeUndefined()
  })

  describe('restoring a kept draft on mount', () => {
    const kept = {
      accession: ACC,
      target: A,
      id: uuid(40),
      body: 'came back',
      sequence: 'NC_000001.1',
      start: '1',
      end: '10',
    }

    it('restores it, exactly, and empties the slot', () => {
      keep(kept)
      mount()
      expect(current().draft).toEqual(kept)
      expect(take(ACC)).toBeUndefined()
    })

    it('does not lose it under StrictMode', () => {
      keep(kept)
      mount(ACC, true)
      expect(current().draft).toEqual(kept)
      expect(take(ACC)).toBeUndefined()
    })

    it('ignores a draft kept for another assembly and leaves it in the slot', () => {
      keep({ ...kept, accession: 'GCF_000000002.1' })
      mount()
      expect(current().draft).toBeUndefined()
      expect(take('GCF_000000002.1')).toBeDefined()
    })

    it('ignores a malformed slot', () => {
      sessionStorage.setItem('gb.comment-draft', '{nope')
      mount()
      expect(current().draft).toBeUndefined()
    })

    it('a restored non-empty draft blocks startDraft', () => {
      keep(kept)
      mount()
      act(() => {
        current().startDraft(B)
      })
      expect(current().draft).toEqual(kept)
      expect(current().draftNotice).toBe(NOTICE)
    })

    it('a draft is kept only once: a remount after the first restore finds nothing', () => {
      keep(kept)
      const first = mount()
      first.unmount()
      mount()
      expect(current().draft).toBeUndefined()
    })
  })

  it('renders its children', () => {
    render(
      <CommentsProvider accession={ACC} viewState={viewState} summaries={summaries}>
        <p>child</p>
      </CommentsProvider>,
    )
    expect(screen.getByText('child')).toBeTruthy()
  })

  describe('refresh', () => {
    const entry = {
      id: '00000000-0000-4000-8000-000000000001',
      sequence: 'NC_000001.1',
      start: 1,
      end: 2,
      comment_count: 1,
      created_at: '2026-12-01T10:00:00Z',
      last_activity_at: '2026-12-01T10:00:00Z',
      preview: 'p',
      author: { display_name: 'A', deleted: false },
    }

    it('starts both versions at 0', () => {
      mount()
      expect(current().markersVersion).toBe(0)
      expect(current().threadVersion).toBe(0)
    })

    it('forgets the cached previews, reloads the comments track once, and bumps both versions', () => {
      mount()
      summaries.set(entry)
      expect(summaries.size).toBe(1)
      act(() => {
        current().refresh()
      })
      expect(summaries.size).toBe(0)
      expect(reload).toHaveBeenCalledTimes(1)
      expect(current().markersVersion).toBe(1)
      expect(current().threadVersion).toBe(1)
      act(() => {
        current().refresh()
      })
      expect(reload).toHaveBeenCalledTimes(2)
      expect(current().markersVersion).toBe(2)
      expect(current().threadVersion).toBe(2)
    })

    it('reloads only the comments track, not other tracks', () => {
      const other = vi.fn()
      const state = {
        session: {
          view: {
            tracks: [
              { configuration: { trackId: 'genes' }, displays: [{ reload: other }] },
              { configuration: { trackId: 'comments' }, displays: [{ reload }] },
            ],
          },
        },
      }
      render(
        <CommentsProvider accession={ACC} viewState={state} summaries={summaries}>
          <Probe />
        </CommentsProvider>,
      )
      act(() => {
        current().refresh()
      })
      expect(reload).toHaveBeenCalledTimes(1)
      expect(other).not.toHaveBeenCalled()
    })

    it('leaves the draft alone', () => {
      mount()
      act(() => {
        current().startDraft(A)
        current().updateDraft({ body: 'typing' })
      })
      act(() => {
        current().refresh()
      })
      expect(current().draft).toEqual({
        accession: ACC,
        target: A,
        id: uuid(1),
        body: 'typing',
        sequence: 'NC_000001.1',
        start: '2',
        end: '5',
      })
    })

    it('after the provider unmounted: the cache is cleared, but no track reload and no throw', () => {
      const tree = render(
        <CommentsProvider accession={ACC} viewState={viewState} summaries={summaries}>
          <Probe />
        </CommentsProvider>,
      )
      const late = current().refresh
      summaries.set(entry)
      tree.unmount()
      expect(() => {
        late()
      }).not.toThrow()
      expect(summaries.size).toBe(0)
      expect(reload).not.toHaveBeenCalled()
    })

    it('under StrictMode a mounted provider still reloads', () => {
      mount(ACC, true)
      act(() => {
        current().refresh()
      })
      expect(reload).toHaveBeenCalledTimes(1)
      expect(current().markersVersion).toBe(1)
    })

    it('does not throw when the view state has no tracks yet', () => {
      render(
        <CommentsProvider accession={ACC} viewState={{}} summaries={summaries}>
          <Probe />
        </CommentsProvider>,
      )
      expect(() => {
        act(() => {
          current().refresh()
        })
      }).not.toThrow()
      expect(current().markersVersion).toBe(1)
    })
  })
})
