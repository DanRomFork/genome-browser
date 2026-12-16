import { describe, expect, it } from 'vitest'
import { annotationSetOfTrack } from '../../src/comments/annotationSets'

const sets = [{ id: 'set-1' }, { id: 'set-2' }]

describe('annotationSetOfTrack', () => {
  it('maps annotations-<set id> to the set id', () => {
    expect(annotationSetOfTrack('annotations-set-1', sets)).toBe('set-1')
    expect(annotationSetOfTrack('annotations-set-2', sets)).toBe('set-2')
  })

  it.each([
    'comments',
    'seq',
    'annotations-',
    'annotations-set-3',
    'set-1',
    'annotations-set-1x',
    'Annotations-set-1',
    '',
  ])('is undefined for the track id %j', (id) => {
    expect(annotationSetOfTrack(id, sets)).toBeUndefined()
  })

  it('is undefined with no annotation sets', () => {
    expect(annotationSetOfTrack('annotations-set-1', [])).toBeUndefined()
  })

  it('does not match a set id that is only a prefix of the track suffix', () => {
    expect(annotationSetOfTrack('annotations-set-10', [{ id: 'set-1' }])).toBeUndefined()
  })
})
