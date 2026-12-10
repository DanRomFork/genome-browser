import react from '@vitejs/plugin-react'
import { defineConfig } from 'vite'

// base is set here, never on the command line: Git Bash rewrites /__probe/ into a Windows path.
export default defineConfig({
  root: 'probe',
  base: '/__probe/',
  plugins: [react()],
  build: {
    outDir: '../dist-probe',
    emptyOutDir: true,
  },
})
