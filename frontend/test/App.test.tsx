// @vitest-environment jsdom
import { render, screen } from '@testing-library/react'
import { describe, expect, it } from 'vitest'
import App from '../src/App'

describe('App', () => {
  it('renders the Genome Browser heading', () => {
    render(<App />)
    expect(screen.getByRole('heading', { level: 1, name: 'Genome Browser' })).toBeTruthy()
  })

  it('renders a single main landmark', () => {
    render(<App />)
    expect(screen.getAllByRole('main')).toHaveLength(1)
  })

  it('cleans up between tests (setup.ts afterEach(cleanup))', () => {
    render(<App />)
    // Would find two headings if the previous tests' renders leaked.
    expect(screen.getAllByRole('heading')).toHaveLength(1)
  })
})
