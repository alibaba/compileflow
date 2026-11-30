import { defineConfig, devices } from '@playwright/test'

import { workbenchChineseLocale } from './playwright.shared.config'

const remoteBase = process.env.COMPILEFLOW_E2E_STATIC_URL

export default defineConfig({
  testDir: './e2e',
  testMatch: 'standalone.smoke.spec.ts',
  timeout: 120_000,
  expect: { timeout: 15_000 },
  workers: 1,
  reporter: 'list',
  use: {
    ...workbenchChineseLocale,
    baseURL: remoteBase ?? 'http://127.0.0.1:4179',
    ...devices['Desktop Chrome'],
    trace: 'retain-on-failure',
    screenshot: 'only-on-failure',
  },
  webServer: remoteBase
    ? undefined
    : {
        command: 'pnpm exec vite preview --host 127.0.0.1 --port 4179 --strictPort',
        url: 'http://127.0.0.1:4179/workbench/',
        reuseExistingServer: false,
        env: {
          ...process.env,
          VITE_COMPILEFLOW_WORKBENCH_MODE: 'standalone',
          VITE_COMPILEFLOW_BASE_PATH: '/workbench/',
          VITE_COMPILEFLOW_USE_BUILT_IN_EXAMPLES: 'true',
        },
      },
})
