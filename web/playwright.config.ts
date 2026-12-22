import { defineConfig, devices } from '@playwright/test'

export default defineConfig({
  testDir: 'e2e',
  timeout: 30_000,
  expect: { timeout: 10_000 },
  // Every test makes its own wallet and recipient, so they can share the local chains.
  fullyParallel: true,
  workers: 3,
  reporter: [['list']],
  use: { baseURL: 'http://127.0.0.1:8420', locale: 'id-ID', trace: 'off', screenshot: 'only-on-failure', actionTimeout: 8_000, launchOptions: { executablePath: process.env.CHROMIUM_PATH } },
  projects: [
    { name: 'phone', use: { ...devices['Pixel 7'] } },
    { name: 'desktop', use: { viewport: { width: 1280, height: 800 } }, grep: /@both/ },
  ],
  globalSetup: './e2e/chains.ts',
  // The same command that docs/self-host.md recommends.
  webServer: { command: 'python3 -m http.server 8420 --bind 127.0.0.1 --directory build', url: 'http://127.0.0.1:8420', reuseExistingServer: false },
})
