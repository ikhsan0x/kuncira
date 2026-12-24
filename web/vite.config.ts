import { execFileSync } from 'node:child_process'
import adapter from '@sveltejs/adapter-static'
import { sveltekit } from '@sveltejs/kit/vite'
import { defineConfig } from 'vitest/config'
import pkg from './package.json' with { type: 'json' }

// A release is named after its version and commit, never after the build time, so that builds can be reproduced.
function commit(): string {
  if (process.env.KUNCIRA_COMMIT) return process.env.KUNCIRA_COMMIT
  try { return execFileSync('git', ['rev-parse', '--short=12', 'HEAD'], { encoding: 'utf8' }).trim() } catch { return 'unknown' }
}
// Like the Android preview, a copy for trying things out says what it is.
const version = `${pkg.version}${process.env.KUNCIRA_PREVIEW ? '-preview' : ''}+${commit()}`

export default defineConfig({
  define: { __KUNCIRA_VERSION__: JSON.stringify(version) },
  plugins: [
    sveltekit({
      adapter: adapter({ fallback: 'index.html' }),
      // Hash routing works on any static server without rewrite rules.
      router: { type: 'hash' },
      version: { name: version },
      csp: {
        mode: 'hash',
        directives: {
          'default-src': ['none'],
          'script-src': ['self'],
          'style-src': ['self'],
          // Only the hidden element in which SvelteKit announces page changes to screen readers.
          'style-src-attr': ['unsafe-hashes', 'sha256-S8qMpvofolR8Mpjy4kQvEm7m1q8clzU4dfDH0AmvZjo='],
          'font-src': ['self'],
          'img-src': ['self', 'data:'],
          'media-src': ['self', 'blob:'],
          'manifest-src': ['self'],
          'worker-src': ['self'],
          // Users can choose their own RPC server, including one on this computer. Every app brings its own relay, over a web socket.
          'connect-src': ['self', 'https:', 'http://localhost:*', 'http://127.0.0.1:*', 'wss:', 'ws://localhost:*', 'ws://127.0.0.1:*'],
          'base-uri': ['none'],
          'form-action': ['none'],
          'require-trusted-types-for': ['script'],
          'trusted-types': ['svelte-trusted-html', 'sveltekit-trusted-url', 'kuncira-worker'],
        },
      },
    }),
  ],
  server: { fs: { allow: ['..'] } },
  worker: { format: 'es' },
  // Inlined files would need data: in the content security policy.
  build: { target: 'es2023', sourcemap: false, assetsInlineLimit: 0 },
  test: { include: ['tests/**/*.test.ts'], environment: 'node' },
})
