import { defineConfig } from 'vite'

// Builds the tests for the website as one file, dist/live-test.js. It stays readable, and the same commit always gives the same bytes.
export default defineConfig({
  publicDir: false,
  build: {
    target: 'es2023', outDir: 'dist', emptyOutDir: true, minify: false, sourcemap: false,
    rolldownOptions: { input: 'src/live-test-worker.ts', output: { format: 'es', entryFileNames: 'live-test.js', codeSplitting: false } },
  },
})
