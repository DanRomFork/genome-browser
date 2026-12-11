// @vitest-environment jsdom
import { render, screen, waitFor } from '@testing-library/react'
import { MemoryRouter } from 'react-router'
import { describe, expect, it } from 'vitest'
import TermsPage from '../../src/account/TermsPage'
import termsScala from '../../../backend/domain/src/main/scala/genomebrowser/domain/accounts/Terms.scala?raw'

describe('TermsPage', () => {
  it('has the title, the heading and a draft note', async () => {
    render(
      <MemoryRouter>
        <TermsPage />
      </MemoryRouter>,
    )
    expect(screen.getByRole('heading', { level: 2, name: 'Terms' })).toBeTruthy()
    expect(screen.getByText(/Draft\./)).toBeTruthy()
    await waitFor(() => {
      expect(document.title).toBe('Terms · Genome Browser')
    })
  })

  it('links the CC BY 4.0 licence safely in a new tab', () => {
    render(<TermsPage />)
    const link = screen.getByRole('link', { name: /CC BY 4\.0/ })
    expect(link.getAttribute('href')).toBe('https://creativecommons.org/licenses/by/4.0/')
    expect(link.getAttribute('target')).toBe('_blank')
    const rel = (link.getAttribute('rel') ?? '').split(/\s+/)
    expect(rel).toContain('noopener')
    expect(rel).toContain('noreferrer')
  })

  it.each([
    /invite-only/,
    /published under the/,
    /credit you by your display name/,
    /deleted user/,
    /patient data/,
    /hash of your password/,
    /without any warranty/,
  ])('covers the point %s', (pattern) => {
    render(<TermsPage />)
    expect(document.body.textContent).toMatch(pattern)
  })

  it('has headings for each part', () => {
    render(<TermsPage />)
    const headings = screen.getAllByRole('heading', { level: 3 }).map((h) => h.textContent)
    expect(headings).toEqual(['What this site is', 'Your comments', 'What not to post', 'What we store', 'No warranty'])
  })
})

describe('terms version', () => {
  it('is shown on the page', () => {
    render(<TermsPage />)
    expect(screen.getByText(/^Version cc-by-4\.0-v1$/)).toBeTruthy()
  })

  it('equals Terms.CurrentVersion in the backend', () => {
    const match = /val\s+CurrentVersion\s*:\s*String\s*=\s*"([^"]+)"/.exec(termsScala)
    expect(match?.[1]).toBeTruthy()
    render(<TermsPage />)
    expect(screen.getByText(`Version ${match?.[1] ?? ''}`)).toBeTruthy()
  })
})
