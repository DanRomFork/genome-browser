import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { debounceLocation } from '../../src/genome/debounceLocation'

describe('debounceLocation', () => {
  beforeEach(() => {
    vi.useFakeTimers()
  })
  afterEach(() => {
    vi.useRealTimers()
  })

  it('emits nothing before 300 ms and the value at 300 ms', () => {
    const emit = vi.fn()
    const d = debounceLocation(emit)
    d.push('a:1..10')
    vi.advanceTimersByTime(299)
    expect(emit).not.toHaveBeenCalled()
    vi.advanceTimersByTime(1)
    expect(emit.mock.calls).toEqual([['a:1..10']])
  })

  it('the last value of a burst wins, and each push restarts the quiet period', () => {
    const emit = vi.fn()
    const d = debounceLocation(emit)
    d.push('a:1..10')
    vi.advanceTimersByTime(200)
    d.push('a:2..11')
    vi.advanceTimersByTime(200)
    expect(emit).not.toHaveBeenCalled()
    d.push('a:3..12')
    vi.advanceTimersByTime(300)
    expect(emit.mock.calls).toEqual([['a:3..12']])
  })

  it('emits each settled value, even if equal to the previous one', () => {
    const emit = vi.fn()
    const d = debounceLocation(emit)
    d.push('a:1..10')
    vi.advanceTimersByTime(300)
    d.push('a:1..10')
    vi.advanceTimersByTime(300)
    expect(emit.mock.calls).toEqual([['a:1..10'], ['a:1..10']])
  })

  it('a burst collapses to one emit of its last value', () => {
    const emit = vi.fn()
    const d = debounceLocation(emit)
    d.push('a:2..11')
    d.push('a:3..12')
    d.push('a:1..10')
    vi.advanceTimersByTime(300)
    expect(emit.mock.calls).toEqual([['a:1..10']])
  })

  it('cancel prevents a pending emit', () => {
    const emit = vi.fn()
    const d = debounceLocation(emit)
    d.push('a:1..10')
    d.cancel()
    vi.advanceTimersByTime(1000)
    expect(emit).not.toHaveBeenCalled()
  })

  it('cancel with nothing pending is harmless, and push works after cancel', () => {
    const emit = vi.fn()
    const d = debounceLocation(emit)
    d.cancel()
    d.push('a:1..10')
    d.cancel()
    d.push('a:5..50')
    vi.advanceTimersByTime(300)
    expect(emit.mock.calls).toEqual([['a:5..50']])
  })

  it('honours a custom delay', () => {
    const emit = vi.fn()
    const d = debounceLocation(emit, 50)
    d.push('x')
    vi.advanceTimersByTime(50)
    expect(emit).toHaveBeenCalledWith('x')
  })
})
