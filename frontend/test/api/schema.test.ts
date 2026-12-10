import { describe, expect, it } from 'vitest'
import type { components } from '../../src/api/schema'

describe('API schema', () => {
  it('Health has status "ok"', () => {
    // Adding a required field to Health in openapi.yaml makes this fail `tsc -b`.
    const health: components['schemas']['Health'] = { status: 'ok' }
    expect(health.status).toBe('ok')
  })
})
