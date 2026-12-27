import { resolve } from 'node:path'

import { defineConfig, devices } from '@playwright/test'

import {
  browserUrl,
  managedBrowserPort,
  managedIntegration,
  managedServerPort,
  serverUrl,
} from './e2e/integration/support/integrationRuntime'
import { workbenchChineseLocale, workbenchServerJar } from './playwright.shared.config'
const executionTarget = process.env.COMPILEFLOW_E2E_EXECUTION_TARGET ?? 'PROCESS'
if (executionTarget !== 'PROCESS' && executionTarget !== 'DURABLE') {
  throw new Error('COMPILEFLOW_E2E_EXECUTION_TARGET must be PROCESS or DURABLE')
}
const durable = executionTarget === 'DURABLE'

export default defineConfig({
  testDir: './e2e/integration',
  outputDir: durable ? 'test-results/durable-integration' : 'test-results',
  ...(durable
    ? { testMatch: 'workbench-durable-*.spec.ts' }
    : { testIgnore: 'workbench-durable-*.spec.ts' }),
  timeout: 30_000,
  workers: 1,
  retries: 0,
  reporter: process.env.CI
    ? [
        ['github'],
        [
          'junit',
          {
            outputFile: durable
              ? 'test-results/workbench-durable-integration-junit.xml'
              : 'test-results/workbench-integration-junit.xml',
          },
        ],
      ]
    : 'list',
  use: {
    ...workbenchChineseLocale,
    baseURL: browserUrl || undefined,
    trace: 'retain-on-failure',
    screenshot: 'only-on-failure',
  },
  projects: [
    {
      name: 'chromium',
      use: { ...devices['Desktop Chrome'] },
    },
  ],
  webServer: managedIntegration
    ? [
        {
          command: 'bash ../scripts/start-integration-server.sh',
          url: `${serverUrl}/actuator/health`,
          env: {
            ...process.env,
            COMPILEFLOW_E2E_SERVER_JAR: resolve(workbenchServerJar('all-in-one')),
            COMPILEFLOW_E2E_SERVER_PORT: String(managedServerPort),
          },
          reuseExistingServer: false,
          timeout: 120_000,
        },
        {
          command: 'node ../scripts/start-secured-edge.mjs',
          url: `${browserUrl}/health`,
          reuseExistingServer: false,
          timeout: 120_000,
          env: {
            ...process.env,
            COMPILEFLOW_SECURED_EDGE_PORT: String(managedBrowserPort),
            COMPILEFLOW_SECURED_UPSTREAM: serverUrl,
          },
        },
      ]
    : undefined,
})
