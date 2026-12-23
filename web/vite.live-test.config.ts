import { defineConfig } from 'vite'

// Builds the tests for the website as one file, dist/live-test.js. It stays readable, and the same commit always gives the same bytes.
// It has a tsconfig of its own, because the one of the app extends a file that does not exist in a fresh clone.
export default defineConfig({
  publicDir: false,
  tsconfig: 'tsconfig.live-test.json',
  build: {
    target: 'es2023', outDir: 'dist', emptyOutDir: true, minify: false, sourcemap: false,
    rolldownOptions: { input: 'src/live-test-worker.ts', output: { format: 'es', entryFileNames: 'live-test.js', codeSplitting: false } },
  },
})
