import { useCallback, useEffect, useState } from 'react'

export type AsyncState<T> = { status: 'loading' } | { status: 'ok'; value: T } | { status: 'error'; error: unknown }

interface Settled<T> {
  run: unknown
  attempt: number
  state: AsyncState<T>
}

/**
 * Runs `run` on mount and whenever its identity changes (wrap it in useCallback) or `retry` is called.
 * The previous call is aborted; an aborted call never updates the state.
 */
export function useAsync<T>(run: (signal: AbortSignal) => Promise<T>): AsyncState<T> & { retry: () => void } {
  const [attempt, setAttempt] = useState(0)
  const [settled, setSettled] = useState<Settled<T>>()

  useEffect(() => {
    const controller = new AbortController()
    const { signal } = controller
    run(signal).then(
      (value) => {
        if (!signal.aborted) setSettled({ run, attempt, state: { status: 'ok', value } })
      },
      (error: unknown) => {
        if (!signal.aborted) setSettled({ run, attempt, state: { status: 'error', error } })
      },
    )
    return () => {
      controller.abort()
    }
  }, [run, attempt])

  const retry = useCallback(() => {
    setAttempt((n) => n + 1)
  }, [])

  const current = settled?.run === run && settled.attempt === attempt ? settled.state : { status: 'loading' as const }
  return { ...current, retry }
}
