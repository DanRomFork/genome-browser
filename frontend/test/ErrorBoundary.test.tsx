// @vitest-environment jsdom
import { render, screen } from '@testing-library/react'
import { afterEach, beforeEach, describe, expect, it, vi, type MockInstance } from 'vitest'
import { ErrorBoundary } from '../src/ErrorBoundary'

function Boom(): never {
  throw new Error('kaboom')
}

let errorSpy: MockInstance
beforeEach(() => {
  errorSpy = vi.spyOn(console, 'error').mockImplementation(() => undefined)
})
afterEach(() => {
  errorSpy.mockRestore()
})

describe('ErrorBoundary', () => {
  it('renders its children when nothing throws', () => {
    render(
      <ErrorBoundary fallback={<p>fallback</p>}>
        <p>child</p>
      </ErrorBoundary>,
    )
    expect(screen.getByText('child')).toBeTruthy()
    expect(screen.queryByText('fallback')).toBeNull()
  })

  it('renders the fallback and logs the error when a child throws', () => {
    render(
      <ErrorBoundary fallback={<p>fallback</p>}>
        <Boom />
      </ErrorBoundary>,
    )
    expect(screen.getByText('fallback')).toBeTruthy()
    expect(errorSpy.mock.calls.some((call) => call.some((a) => a instanceof Error && a.message === 'kaboom'))).toBe(
      true,
    )
  })

  it('contains the failure: siblings outside the boundary stay', () => {
    render(
      <>
        <p>outside</p>
        <ErrorBoundary fallback={<p>fallback</p>}>
          <Boom />
        </ErrorBoundary>
      </>,
    )
    expect(screen.getByText('outside')).toBeTruthy()
  })
})
