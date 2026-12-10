import type { Page } from '@playwright/test'
import { expect, test, type CspViolation } from '../support/fixtures.ts'

async function injectInlineScript(page: Page): Promise<void> {
  await page.goto('/')
  await page.evaluate(() => {
    const script = document.createElement('script')
    script.textContent = 'window.__injected = true'
    document.body.append(script)
  })
}

test('the CSP detector reports an injected inline script', async ({ page, csp }) => {
  await injectInlineScript(page)
  // take() clears, so accumulate. A browser may report one script as more than one violation.
  const seen: CspViolation[] = []
  await expect
    .poll(() => {
      seen.push(...csp.take())
      return seen.length
    })
    .toBeGreaterThanOrEqual(1)
  expect(['script-src-elem', 'script-src']).toContain(seen[0]?.effectiveDirective)
})

test('a taken violation does not fail the test, and take() clears it', async ({ page, csp }) => {
  await injectInlineScript(page)
  const seen: CspViolation[] = []
  await expect
    .poll(() => {
      seen.push(...csp.take())
      return seen.length
    })
    .toBeGreaterThanOrEqual(1)
  expect(csp.take()).toEqual([])
})

// The fixture must fail a test that leaves a violation untaken: this one is expected to fail.
test('an untaken violation fails the test', async ({ page }) => {
  test.fail()
  await injectInlineScript(page)
})
