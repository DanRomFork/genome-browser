import { useCallback, useRef, useState } from 'react'

/** `guard` runs `fn` unless a previous call is still in flight. */
export function useSubmitting(): { submitting: boolean; guard: (fn: () => Promise<void>) => Promise<void> } {
  const running = useRef(false)
  const [submitting, setSubmitting] = useState(false)
  const guard = useCallback(async (fn: () => Promise<void>) => {
    if (running.current) return
    running.current = true
    setSubmitting(true)
    try {
      await fn()
    } finally {
      running.current = false
      setSubmitting(false)
    }
  }, [])
  return { submitting, guard }
}
