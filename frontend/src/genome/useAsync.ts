import { useCallback, useEffect, useState } from 'react'

export type AsyncState<T> = { status: 'loading' } | { status: 'ok'; value: T } | { status: 'error'; error: unknown }

interface Settled<T> {
  run: unknown
  key: unknown
  attempt: number
  state: AsyncState<T>
}

/**
 * Runs `run` on mount and whenever its identity changes (wrap it in useCallback) or `retry` is called.
 * The previous call is aborted; an aborted call never updates the state.
 * `key` is an extra trigger: when it changes the call is made again, although `run` is the same.
 */
export function useAsync<T>(
  run: (signal: AbortSignal) => Promise<T>,
  key: unknown = 0,
): AsyncState<T> & { retry: () => void } {
  const [attempt, setAttempt] = useState(0)
  const [settled, setSettled] = useState<Settled<T>>()

  useEffect(() => {
    const controller = new AbortController()
    const { signal } = controller
    run(signal).then(
      (value) => {
        if (!signal.aborted) setSettled({ run, key, attempt, state: { status: 'ok', value } })
      },
      (error: unknown) => {
        if (!signal.aborted) setSettled({ run, key, attempt, state: { status: 'error', error } })
      },
    )
    return () => {
      controller.abort()
    }
  }, [run, key, attempt])

  const retry = useCallback(() => {
    setAttempt((n) => n + 1)
  }, [])

  const current =
    settled?.run === run && settled.key === key && settled.attempt === attempt
      ? settled.state
      : { status: 'loading' as const }
  return { ...current, retry }
}
