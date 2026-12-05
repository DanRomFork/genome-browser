/// <reference types="vitest/config" />
import react from '@vitejs/plugin-react'
import { defineConfig } from 'vite'
// SPIKE: remove in Phase 4: spike CSP and test endpoint (nginx sends the real CSP)
import { spikeCsp } from './spike/csp.ts'
import { spikeApi } from './spike/vite-plugin-spike-api.ts'

export default defineConfig({
  plugins: [react(), spikeApi()],
  server: {
    proxy: {
      '/api': 'http://localhost:8080',
    },
  },
  preview: {
    headers: { 'Content-Security-Policy': spikeCsp },
  },
  test: {
    environment: 'node',
  },
})
