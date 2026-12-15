// @vitest-environment jsdom
/* eslint-disable @typescript-eslint/no-explicit-any, @typescript-eslint/no-unsafe-assignment, @typescript-eslint/no-unsafe-member-access, @typescript-eslint/no-unsafe-call -- JBrowse's session tree is untyped */
import { createViewState } from '@jbrowse/react-linear-genome-view2'
import { describe, expect, it } from 'vitest'
import { navigateTo } from '../../src/genome/jbrowse'
import { paddedRegion } from '../../src/genome/location'

const LENGTH = 5000

async function readyState(): Promise<any> {
  const state: any = createViewState({
    assembly: {
      name: 'asm',
      sequence: {
        type: 'ReferenceSequenceTrack',
        trackId: 'seq',
        adapter: {
          type: 'FromConfigSequenceAdapter',
          features: [{ refName: 'ctgA', uniqueId: 'a', start: 0, end: LENGTH, seq: 'A'.repeat(LENGTH) }],
        },
      },
    },
    tracks: [],
    defaultSession: { name: 's', view: { id: 'v', type: 'LinearGenomeView', tracks: [] } },
    location: 'ctgA:1..1000',
  })
  state.session.view.setWidth(1000)
  await state.assemblyManager.waitForAssembly('asm')
  await new Promise((resolve) => setTimeout(resolve, 100))
  return state
}

describe('navigateTo', () => {
  it('moves the view to a region inside the sequence', async () => {
    const state = await readyState()
    navigateTo(state, { refName: 'ctgA', start: 1000, end: 2000 })
    expect(String(state.session.view.visibleLocStrings)).toMatch(/ctgA:1,?001\.\.2,?000/)
  })

  it('does nothing for a state without a view', () => {
    expect(() => {
      navigateTo({}, { refName: 'ctgA', start: 0, end: 10 })
    }).not.toThrow()
  })

  // "Show in view" passes paddedRegion(thread span). Near the end of a sequence that region runs past it, and
  // JBrowse refuses a region outside the sequence.
  it.each([
    [4900, 5000],
    [4990, 4991],
    [3500, 4900],
  ])(
    '"Show in view" for a thread at %i..%i near the sequence end does not throw and shows the thread',
    async (start, end) => {
      const state = await readyState()
      expect(paddedRegion({ refName: 'ctgA', start, end }).end).toBeGreaterThan(LENGTH)
      expect(() => {
        navigateTo(state, paddedRegion({ refName: 'ctgA', start, end }))
      }).not.toThrow()
      expect(String(state.session.view.visibleLocStrings)).toContain('ctgA:')
    },
  )
})
