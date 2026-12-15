// @vitest-environment jsdom
import { describe, expect, it } from 'vitest'
import { isInTrack } from '../../src/genome/jbrowse'

const state = { session: { view: { id: 'view1' } } } as unknown

function container(testId: string): HTMLElement {
  const el = document.createElement('div')
  el.setAttribute('data-testid', testId)
  const canvas = document.createElement('canvas')
  el.append(canvas)
  document.body.append(el)
  return el
}

describe('isInTrack', () => {
  it('is true inside the named track container of this view, at any depth', () => {
    const track = container('trackRenderingContainer-view1-comments')
    expect(isInTrack(track, state, 'comments')).toBe(true)
    expect(isInTrack(track.firstElementChild, state, 'comments')).toBe(true)
  })

  it('is false inside another track, even one whose id ends in "-comments", and in another view', () => {
    expect(isInTrack(container('trackRenderingContainer-view1-genes').firstElementChild, state, 'comments')).toBe(false)
    expect(isInTrack(container('trackRenderingContainer-view1-x-comments').firstElementChild, state, 'comments')).toBe(
      false,
    )
    expect(isInTrack(container('trackRenderingContainer-view2-comments').firstElementChild, state, 'comments')).toBe(
      false,
    )
  })

  it('is false outside any track, for null or non-elements, and without a view', () => {
    expect(isInTrack(document.body, state, 'comments')).toBe(false)
    expect(isInTrack(null, state, 'comments')).toBe(false)
    expect(isInTrack(window, state, 'comments')).toBe(false)
    const track = container('trackRenderingContainer-view1-comments')
    expect(isInTrack(track, {}, 'comments')).toBe(false)
  })
})
