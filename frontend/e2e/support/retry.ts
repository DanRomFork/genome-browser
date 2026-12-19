/**
 * Runs `attempt`; if it throws, logs why, waits `pauseMs` and runs it once more, whose error (if any) is the one thrown.
 * For steps that fail on passing network trouble, such as Maven Central answering 429 while the images build.
 */
export async function retryOnce<T>(
  what: string,
  attempt: () => T,
  pauseMs: number,
  sleep: (ms: number) => Promise<void> = (ms) => new Promise((resolve) => setTimeout(resolve, ms)),
): Promise<T> {
  try {
    return attempt()
  } catch (error) {
    const reason = error instanceof Error ? error.message.split('\n')[0] : String(error)
    console.warn(`${what} failed (${reason}); retrying once in ${String(Math.round(pauseMs / 1000))} s`)
    await sleep(pauseMs)
    return attempt()
  }
}
