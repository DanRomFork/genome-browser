import { failureFromRejection, failureFromResponse } from './errors'

interface Result {
  data?: unknown
  error?: unknown
  response: Response
}

/**
 * Only a rejected request goes through failureFromRejection; an HTTP error keeps its status and code.
 * Writes pass no signal: they are not cancelled by unmounting.
 */
export async function send<R extends Result>(
  signal: AbortSignal | undefined,
  request: () => Promise<R>,
): Promise<NonNullable<R['data']>> {
  let result: R
  try {
    result = await request()
  } catch (e) {
    throw failureFromRejection(e, signal ?? new AbortController().signal)
  }
  if (result.data !== undefined && result.data !== null) return result.data
  throw failureFromResponse(result.response, result.error)
}

/** For operations that answer 204: resolves when the response is ok, whatever (no) body it has. */
export async function sendNoContent(request: () => Promise<Result>, signal?: AbortSignal): Promise<void> {
  let result: Result
  try {
    result = await request()
  } catch (e) {
    throw failureFromRejection(e, signal ?? new AbortController().signal)
  }
  if (!result.response.ok) throw failureFromResponse(result.response, result.error)
}
