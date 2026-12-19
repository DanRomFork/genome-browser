import { afterEach, describe, expect, it, vi } from 'vitest'
import { retryOnce } from '../../e2e/support/retry.ts'

describe('retryOnce', () => {
  afterEach(() => {
    vi.restoreAllMocks()
  })

  it('returns the first result without pausing when the attempt succeeds', async () => {
    const attempt = vi.fn(() => 'built')
    const sleep = vi.fn(() => Promise.resolve())
    await expect(retryOnce('Building', attempt, 60_000, sleep)).resolves.toBe('built')
    expect(attempt).toHaveBeenCalledTimes(1)
    expect(sleep).not.toHaveBeenCalled()
  })

  it('pauses, then tries once more after a failure, and returns the second result', async () => {
    const warn = vi.spyOn(console, 'warn').mockImplementation(() => undefined)
    const attempt = vi
      .fn<() => string>()
      .mockImplementationOnce(() => {
        throw new Error('Command failed: docker compose build\nHTTP 429')
      })
      .mockImplementationOnce(() => 'built')
    const sleep = vi.fn(() => Promise.resolve())
    await expect(retryOnce('Building the images', attempt, 60_000, sleep)).resolves.toBe('built')
    expect(attempt).toHaveBeenCalledTimes(2)
    expect(sleep).toHaveBeenCalledExactlyOnceWith(60_000)
    expect(warn).toHaveBeenCalledExactlyOnceWith(
      'Building the images failed (Command failed: docker compose build); retrying once in 60 s',
    )
  })

  it('tries only twice: the second error is the one thrown', async () => {
    vi.spyOn(console, 'warn').mockImplementation(() => undefined)
    let calls = 0
    const attempt = vi.fn(() => {
      calls += 1
      throw new Error(`failure ${String(calls)}`)
    })
    const sleep = vi.fn(() => Promise.resolve())
    await expect(retryOnce('Building', attempt, 1_000, sleep)).rejects.toThrow('failure 2')
    expect(attempt).toHaveBeenCalledTimes(2)
    expect(sleep).toHaveBeenCalledTimes(1)
  })

  it('does not retry until the pause is over', async () => {
    vi.spyOn(console, 'warn').mockImplementation(() => undefined)
    let release: () => void = () => undefined
    const sleep = vi.fn(() => new Promise<void>((resolve) => (release = resolve)))
    const attempt = vi
      .fn<() => string>()
      .mockImplementationOnce(() => {
        throw new Error('429')
      })
      .mockImplementationOnce(() => 'built')
    const result = retryOnce('Building', attempt, 60_000, sleep)
    await vi.waitFor(() => {
      expect(sleep).toHaveBeenCalled()
    })
    expect(attempt).toHaveBeenCalledTimes(1)
    release()
    await expect(result).resolves.toBe('built')
    expect(attempt).toHaveBeenCalledTimes(2)
  })
})
