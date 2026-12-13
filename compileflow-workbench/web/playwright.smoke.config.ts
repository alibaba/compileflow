import { defineConfig, devices } from '@playwright/test'

import { workbenchChineseLocale } from './playwright.shared.config'

export default defineConfig({
  testDir: './e2e',
  testMatch: [
    'learn-example.smoke.spec.ts',
    'learn-help-readability.spec.ts',
    'authoring-integrity.smoke.spec.ts',
    'workbench.smoke.spec.ts',
    'home-node-handoff.spec.ts',
    'designer-inspector.spec.ts',
    'inspector-layout.spec.ts',
    'shell-navigation.smoke.spec.ts',
    'global-search-layout.spec.ts',
    'editor-discoverability.spec.ts',
    'editor-touch-theme-zoom.spec.ts',
    'designer-theme-outline.spec.ts',
    'designer-viewport-stability.spec.ts',
    'editor-session-continuity.spec.ts',
    'method-mapping-keyboard.spec.ts',
    'palette-touch.spec.ts',
    'local-draft-concurrency.smoke.spec.ts',
    'operate-designer-bridge.spec.ts',
    'settings.smoke.spec.ts',
    'durable-runs.smoke.spec.ts',
    'tbbpm-designer.spec.ts',
  ],
  timeout: 30_000,
  expect: { timeout: 10_000 },
  fullyParallel: false,
  workers: 1,
  retries: process.env.CI ? 2 : 0,
  reporter: process.env.CI ? 'github' : 'html',
  use: {
    ...workbenchChineseLocale,
    baseURL: 'http://localhost:5173',
    trace: 'on-first-retry',
    screenshot: 'only-on-failure',
    video: 'retain-on-failure',
  },
  projects: [
    {
      name: 'chromium',
      use: { ...devices['Desktop Chrome'] },
    },
  ],
  webServer: [
    {
      command: 'pnpm --dir ../dev-gateway exec tsx src/server.ts',
      url: 'http://127.0.0.1:3001/health',
      reuseExistingServer: false,
      timeout: 120_000,
      env: {
        ...process.env,
        COMPILEFLOW_DEV_GATEWAY_PORT: '3001',
      },
    },
    {
      command: 'pnpm dev --strictPort',
      url: 'http://localhost:5173',
      reuseExistingServer: false,
      timeout: 120_000,
      env: {
        ...process.env,
        COMPILEFLOW_DEV_GATEWAY_PORT: '3001',
        VITE_COMPILEFLOW_WORKBENCH_MODE: 'connected',
        VITE_COMPILEFLOW_OPERATE_MODE: 'mock',
        VITE_COMPILEFLOW_USE_BUILT_IN_EXAMPLES: 'true',
      },
    },
  ],
})
