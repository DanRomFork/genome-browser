// @vitest-environment jsdom
import { render, screen } from '@testing-library/react'
import { afterEach, describe, expect, it } from 'vitest'
import type { ThreadSummary } from '../../src/api/comments'
import { MarkerPreview } from '../../src/comments/MarkerPreview'

function summary(over: Partial<ThreadSummary> = {}): ThreadSummary {
  return {
    id: '00000000-0000-4000-8000-000000000001',
    sequence: 'ctgA',
    start: 10,
    end: 20,
    comment_count: 1,
    created_at: '2026-12-01T10:00:00Z',
    last_activity_at: '2026-12-01T10:00:00Z',
    preview: 'a short preview',
    author: { display_name: 'Alice', deleted: false },
    ...over,
  }
}

const setWidth = (w: number) => {
  Object.defineProperty(window, 'innerWidth', { value: w, configurable: true, writable: true })
}
const setHeight = (h: number) => {
  Object.defineProperty(window, 'innerHeight', { value: h, configurable: true, writable: true })
}
afterEach(() => {
  setWidth(1024)
  setHeight(768)
})

describe('MarkerPreview', () => {
  it('renders nothing without a summary', () => {
    const { container } = render(<MarkerPreview summary={undefined} x={10} y={10} />)
    expect(container.innerHTML).toBe('')
    expect(screen.queryByRole('tooltip')).toBeNull()
  })

  it('shows the label, preview, author and count', () => {
    render(<MarkerPreview summary={summary({ feature_label: 'exon 1 of XM_1', comment_count: 3 })} x={10} y={10} />)
    const tip = screen.getByRole('tooltip')
    expect(tip.textContent).toContain('exon 1 of XM_1')
    expect(tip.textContent).toContain('a short preview')
    expect(tip.textContent).toContain('Alice')
    expect(tip.textContent).toContain('3 comments')
  })

  it('omits the label when there is none', () => {
    render(<MarkerPreview summary={summary()} x={10} y={10} />)
    const tip = screen.getByRole('tooltip')
    expect(tip.querySelector('.in-view-label')).toBeNull()
    expect(tip.textContent).toContain('a short preview')
  })

  it('mutes a deleted author, not a live one', () => {
    const { rerender } = render(
      <MarkerPreview summary={summary({ author: { display_name: 'Gone', deleted: true } })} x={1} y={1} />,
    )
    expect(screen.getByText('Gone').className).toContain('muted')
    rerender(<MarkerPreview summary={summary()} x={1} y={1} />)
    expect(screen.getByText('Alice').className).not.toContain('muted')
  })

  it.each([
    [1, '1 comment'],
    [2, '2 comments'],
    [10, '10 comments'],
  ])('count %i reads "%s"', (n, text) => {
    render(<MarkerPreview summary={summary({ comment_count: n })} x={1} y={1} />)
    const tip = screen.getByRole('tooltip').textContent
    expect(tip).toContain(text)
    if (n === 1) expect(tip).not.toContain('1 comments')
  })

  it('sits to the right of and below the pointer', () => {
    setWidth(1000)
    render(<MarkerPreview summary={summary()} x={100} y={50} />)
    const tip = screen.getByRole('tooltip')
    expect(tip.style.left).toBe('114px')
    expect(tip.style.top).toBe('64px')
    expect(tip.style.right).toBe('')
  })

  // The box is taken as at most 310 px wide and 130 px high, 14 px from the pointer.
  it('flips to the left of the pointer when the box would cross the right edge', () => {
    setWidth(1000)
    render(<MarkerPreview summary={summary()} x={800} y={50} />)
    const tip = screen.getByRole('tooltip')
    expect(tip.style.left).toBe('')
    expect(tip.style.right).toBe('214px')
    expect(tip.style.top).toBe('64px')
  })

  it('does not flip when the box just fits', () => {
    setWidth(1000)
    render(<MarkerPreview summary={summary()} x={676} y={0} />)
    const tip = screen.getByRole('tooltip')
    expect(tip.style.left).toBe('690px')
    expect(tip.style.right).toBe('')
  })

  it('flips one pixel further right', () => {
    setWidth(1000)
    render(<MarkerPreview summary={summary()} x={677} y={0} />)
    expect(screen.getByRole('tooltip').style.right).toBe('337px')
  })

  it('in a narrow window the flipped box still starts inside the left edge', () => {
    setWidth(400)
    render(<MarkerPreview summary={summary()} x={200} y={0} />)
    const tip = screen.getByRole('tooltip')
    expect(tip.style.left).toBe('')
    expect(tip.style.right).toBe('90px')
  })

  it('goes above the pointer near the bottom edge', () => {
    setHeight(700)
    render(<MarkerPreview summary={summary()} x={100} y={600} />)
    const tip = screen.getByRole('tooltip')
    expect(tip.style.top).toBe('')
    expect(tip.style.bottom).toBe('114px')
  })

  it('user text is rendered literally, never as markup or links', () => {
    const hostile = [
      '<img src=x onerror=alert(1)>',
      '<script>alert(1)</script>',
      'https://evil.example',
      '[a](javascript:alert(1))',
    ].join(' ')
    render(
      <MarkerPreview
        summary={summary({
          preview: hostile,
          feature_label: hostile,
          author: { display_name: hostile, deleted: false },
        })}
        x={5}
        y={5}
      />,
    )
    const tip = screen.getByRole('tooltip')
    expect(tip.querySelector('img, script, a, iframe')).toBeNull()
    expect(tip.querySelector('.marker-preview-text')?.textContent).toBe(hostile)
    expect(tip.querySelector('.in-view-label')?.textContent).toBe(hostile)
    expect(tip.querySelector('.comment-author')?.textContent).toBe(hostile)
    expect(tip.innerHTML).not.toContain('<img')
    expect(tip.innerHTML).not.toContain('<script')
  })
})
