import { readFileSync } from 'node:fs'
import { expect, test as base } from '@playwright/test'
import { usersFile } from './stack.ts'

export interface E2eUser {
  email: string
  display_name: string
  password: string
  session: string
}

export interface CspViolation {
  effectiveDirective: string
  blockedURI: string
  sourceFile: string
  lineNumber: number
}

export interface Csp {
  /** Returns the violations seen so far and clears them, so the test does not fail on them. */
  take: () => CspViolation[]
}

interface Fixtures {
  csp: Csp
  /** Opt-in: console errors, page errors and failed same-origin requests since the test started. Assert it is empty. */
  pageProblems: string[]
  users: Record<'alice' | 'bob', E2eUser>
  signedIn: (user: E2eUser) => Promise<void>
}

export const test = base.extend<Fixtures>({
  csp: [
    // Depends on page so it is torn down before the pages close and can flush them.
    async ({ page }, use) => {
      const context = page.context()
      const violations: CspViolation[] = []
      await context.exposeBinding('__cspViolation', (_source, violation: CspViolation) => {
        violations.push(violation)
      })
      await context.addInitScript(() => {
        document.addEventListener('securitypolicyviolation', (event) => {
          const report = (window as unknown as Record<string, (v: unknown) => void>).__cspViolation
          report({
            effectiveDirective: event.effectiveDirective,
            blockedURI: event.blockedURI,
            sourceFile: event.sourceFile,
            lineNumber: event.lineNumber,
          })
        })
      })
      await use({
        take: () => violations.splice(0),
      })
      // Violation events and their binding calls are asynchronous. The evaluate queues one in-page task behind any
      // already-queued violation events, so they are reported first. The 50 ms is not a duration to tune.
      await Promise.all(
        context
          .pages()
          .map((p) => p.evaluate(() => new Promise((resolve) => setTimeout(resolve, 50))).catch(() => undefined)),
      )
      expect(violations, 'CSP violations').toEqual([])
    },
    { auto: true },
  ],

  pageProblems: async ({ page, baseURL }, use) => {
    const origin = new URL(baseURL ?? 'https://localhost:8443').origin
    const problems: string[] = []
    page.on('console', (message) => {
      if (message.type() !== 'error') return
      // The location (url:line) is appended after the text, so filters on the text still match.
      const { url, lineNumber } = message.location()
      problems.push(`console: ${message.text()}${url ? ` [${url}:${String(lineNumber)}]` : ''}`)
    })
    page.on('pageerror', (error) => problems.push(`pageerror: ${error.message}`))
    page.on('requestfailed', (request) => {
      const url = new URL(request.url())
      // Same-origin requests the page asked for; a favicon probe is browser-initiated.
      if (url.origin === origin && url.pathname !== '/favicon.ico') {
        problems.push(`request failed: ${request.url()} (${request.failure()?.errorText ?? 'unknown'})`)
      }
    })
    await use(problems)
  },

  // eslint-disable-next-line no-empty-pattern -- Playwright requires a destructuring pattern for the fixture arguments
  users: async ({}, use) => {
    const file = JSON.parse(readFileSync(usersFile, 'utf8')) as { users: E2eUser[] }
    const byName = (name: string): E2eUser => {
      const user = file.users.find((u) => u.email.startsWith(`${name}@`))
      if (!user) throw new Error(`no seeded user ${name} in ${usersFile}`)
      return user
    }
    await use({ alice: byName('alice'), bob: byName('bob') })
  },

  signedIn: async ({ context }, use) => {
    await use(async (user) => {
      await context.addCookies([
        {
          name: 'gb_session',
          value: user.session,
          domain: 'localhost',
          path: '/api',
          secure: true,
          httpOnly: true,
          sameSite: 'Lax',
        },
      ])
    })
  },
})

export { expect }
