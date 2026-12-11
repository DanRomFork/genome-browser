import type { components } from './schema'

export type ErrorCode = components['schemas']['ErrorCode']

/**
 * A failed API call. `status` is the HTTP status, or 0 when there was no usable response:
 * the request failed (network, DNS, TLS) or a success body could not be parsed.
 * `code` comes from an ApiError body; it is a string because a newer server may send a code
 * this build does not know (compare against `ErrorCode` values).
 */
export class ApiFailure extends Error {
  readonly status: number
  readonly code: string | undefined
  /** Seconds from an integer Retry-After header, when the response had one. */
  readonly retryAfter: number | undefined

  constructor(status: number, message: string, code?: string, options?: ErrorOptions & { retryAfter?: number }) {
    super(message, options)
    this.name = 'ApiFailure'
    this.status = status
    this.code = code
    this.retryAfter = options?.retryAfter
  }
}

export function failureFromResponse(response: Response, body: unknown): ApiFailure {
  const detail = apiErrorDetail(body)
  const retryAfter = retryAfterSeconds(response)
  const options = retryAfter === undefined ? undefined : { retryAfter }
  return detail
    ? new ApiFailure(response.status, detail.message, detail.code, options)
    : new ApiFailure(response.status, `HTTP ${String(response.status)}`, undefined, options)
}

function retryAfterSeconds(response: Response): number | undefined {
  const raw = response.headers.get('Retry-After')?.trim()
  return raw !== undefined && /^\d+$/.test(raw) ? Number(raw) : undefined
}

/** An abort (the signal's own reason, or an AbortError) is rethrown as is so callers can ignore it. */
export function failureFromRejection(error: unknown, signal: AbortSignal): unknown {
  if ((signal.aborted && error === signal.reason) || (error instanceof Error && error.name === 'AbortError'))
    return error
  const message = error instanceof Error ? error.message : String(error)
  return new ApiFailure(0, message, undefined, { cause: error })
}

function apiErrorDetail(body: unknown): { code: string; message: string } | undefined {
  if (typeof body !== 'object' || body === null || !('error' in body)) return undefined
  const { error } = body
  if (typeof error !== 'object' || error === null) return undefined
  if (!('code' in error) || !('message' in error)) return undefined
  if (typeof error.code !== 'string' || typeof error.message !== 'string') return undefined
  return { code: error.code, message: error.message }
}
