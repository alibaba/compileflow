import { defineConfig, devices } from '@playwright/test'

const remoteBase = process.env.COMPILEFLOW_E2E_SITE_URL
const port = Number(process.env.COMPILEFLOW_SITE_TEST_PORT ?? 4321)
if (!Number.isInteger(port) || port < 1024 || port > 65535) throw new Error('Invalid website test port')
const localBase = 'http://127.0.0.1:' + port

export default defineConfig({
  testDir: './tests',
  timeout: 60_000,
  expect: { timeout: 15_000 },
  workers: 1,
  reporter: 'list',
  use: { ...devices['Desktop Chrome'], baseURL: remoteBase ?? localBase, trace: 'retain-on-failure' },
  webServer: remoteBase ? undefined : {
    // Keep this preview in Playwright's process tree, independent of any local server.
    command: 'pnpm exec astro preview --ignore-lock --host 127.0.0.1 --port ' + port,
    url: localBase,
    reuseExistingServer: false,
  },
})
