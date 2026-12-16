// @vitest-environment jsdom
import { render, screen } from '@testing-library/react'
import { MemoryRouter } from 'react-router'
import { describe, expect, it } from 'vitest'
import type { Comment } from '../../src/api/comments'
import { SessionProvider } from '../../src/account/SessionContext'
import { ApiProvider, type Api } from '../../src/api/ApiContext'
import { CommentItem } from '../../src/comments/CommentItem'
import { MarkerPreview } from '../../src/comments/MarkerPreview'
import { TestCommentsProvider } from '../support/commentsProvider'
import { fakeAccounts, fakeComments } from '../support/fakeApi'

const api: Api = {
  comments: fakeComments(),
  accounts: fakeAccounts(),
  catalog: { listAssemblies: () => Promise.resolve([]), getJBrowseConfig: () => Promise.reject(new Error('unused')) },
}

function item(over: Partial<Comment>) {
  const c: Comment = {
    id: '00000000-0000-4000-8000-000000000001',
    status: 'visible',
    body: 'x',
    author: { display_name: 'Alice', deleted: false },
    revision: 1,
    created_at: '2026-12-01T10:00:00Z',
    mine: false,
    ...over,
  }
  return render(
    <ApiProvider api={api}>
      <SessionProvider>
        <MemoryRouter>
          <TestCommentsProvider accession="GCF_000000001.1">
            <CommentItem
              comment={c}
              onDeleted={() => undefined}
              onUnauthorized={() => undefined}
              editing={false}
              canEdit
              threadStatus="ok"
              onEdit={() => undefined}
              onEditDone={() => undefined}
              reportEdit={() => undefined}
            />
          </TestCommentsProvider>
        </MemoryRouter>
      </SessionProvider>
    </ApiProvider>,
  )
}

describe('CommentItem and Markdown', () => {
  it('a visible comment renders its Markdown inside div.comment-body', () => {
    const { container } = item({ body: 'hello **there**\n\n- a\n- b' })
    const body = container.querySelector('div.comment-body')
    expect(body?.querySelector('strong')?.textContent).toBe('there')
    expect(body?.querySelectorAll('li')).toHaveLength(2)
    expect(container.querySelector('p.comment-body')).toBeNull()
  })

  it('a visible comment with raw HTML shows it as text', () => {
    const { container } = item({ body: '<img src=x onerror=alert(1)>' })
    expect(container.querySelector('img')).toBeNull()
    expect(container.querySelector('.comment-body')?.textContent).toBe('<img src=x onerror=alert(1)>')
  })

  it('[deleted] placeholder stays plain text', () => {
    const { container } = item({ status: 'deleted', body: undefined, author: undefined })
    expect(container.textContent).toBe('[deleted]')
    expect(container.querySelector('.comment-body')).toBeNull()
    expect(container.querySelector('a, em, strong')).toBeNull()
  })

  it('[removed by a moderator] placeholder stays plain text', () => {
    const { container } = item({ status: 'hidden', body: undefined, author: undefined })
    expect(container.textContent).toBe('[removed by a moderator]')
    expect(container.querySelector('a, em, strong, .comment-body')).toBeNull()
  })

  it('a placeholder is never run through Markdown even if the body looked like it', () => {
    const { container } = item({ status: 'hidden', body: '**bold** [x](https://e.org)', author: undefined })
    expect(container.querySelector('strong, a')).toBeNull()
    expect(container.textContent).toBe('[removed by a moderator]')
  })
})

describe('previews stay plain text', () => {
  it('the hover preview shows **bold** literally', () => {
    render(
      <MarkerPreview
        summary={{
          id: '00000000-0000-4000-8000-000000000001',
          sequence: 'ctgA',
          start: 1,
          end: 2,
          comment_count: 1,
          created_at: '2026-12-01T10:00:00Z',
          last_activity_at: '2026-12-01T10:00:00Z',
          preview: '**bold** `c` [l](https://e.org)',
          author: { display_name: 'Alice', deleted: false },
        }}
        x={1}
        y={1}
      />,
    )
    const tip = screen.getByRole('tooltip')
    expect(tip.textContent).toContain('**bold** `c` [l](https://e.org)')
    expect(tip.querySelector('strong, code, a')).toBeNull()
  })
})
