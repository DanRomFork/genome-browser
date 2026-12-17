import { defineConfig, devices } from '@playwright/test'

// Local-only measurement against a running stack (see e2e/test/measure/bytes-per-navigation.spec.ts). Not part of CI.
export default defineConfig({
  testDir: 'e2e/test/measure',
  workers: 1,
  retries: 0,
  timeout: 300_000,
  reporter: 'list',
  use: {
    baseURL: process.env.MEASURE_BASE_URL ?? 'https://localhost',
    ignoreHTTPSErrors: true,
  },
  projects: [{ name: 'chromium', use: { ...devices['Desktop Chrome'] } }],
})
