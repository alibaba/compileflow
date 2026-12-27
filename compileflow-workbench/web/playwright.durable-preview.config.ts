import { defineConfig, devices } from '@playwright/test'

import { browserUrl } from './e2e/integration/support/integrationRuntime'

if (!process.env.COMPILEFLOW_E2E_SERVER_URL || !process.env.COMPILEFLOW_E2E_BROWSER_URL) {
  throw new Error('Durable preview acceptance requires explicit isolated Server and browser URLs')
}

export default defineConfig({
  testDir: './e2e/preview',
  outputDir: 'test-results/durable-preview',
  timeout: 120_000,
  workers: 1,
  retries: 0,
  reporter: 'list',
  use: {
    baseURL: browserUrl,
    locale: 'en-US',
    trace: 'retain-on-failure',
    screenshot: 'only-on-failure',
  },
  projects: [{ name: 'chromium', use: { ...devices['Desktop Chrome'] } }],
})
