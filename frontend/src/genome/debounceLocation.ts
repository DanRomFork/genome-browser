export interface LocationDebouncer {
  push(value: string): void
  cancel(): void
}

/** The last pushed value wins after `delayMs` of quiet. Deduplication against the URL is the caller's job. */
export function debounceLocation(emit: (value: string) => void, delayMs = 300): LocationDebouncer {
  let timer: ReturnType<typeof setTimeout> | undefined
  return {
    push(value) {
      clearTimeout(timer)
      timer = setTimeout(() => {
        timer = undefined
        emit(value)
      }, delayMs)
    },
    cancel() {
      clearTimeout(timer)
      timer = undefined
    },
  }
}
