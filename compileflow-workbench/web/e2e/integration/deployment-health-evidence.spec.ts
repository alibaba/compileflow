import { expect, test, type Page } from '@playwright/test'

import type { CanaryHealthEvaluationResponse, Deployment } from '../../src/shared/contracts'

const evaluatedReason = 'Canary metrics are within the configured thresholds.'

async function installHealthFixture(page: Page) {
  let current: Deployment = {
    id: 'health-evidence-rollout',
    processCode: 'deployment.health-evidence',
    alias: 'PROD',
    version: 'v2',
    baselineVersion: 'v1',
    operation: 'deploy',
    strategy: 'canary',
    status: 'in_progress',
    canaryWeightBps: 1_000,
    revision: '1',
    baseRouteRevision: '1',
    routeRevision: '2',
    createdAt: '2026-11-30T00:00:00Z',
    createdBy: 'test-operator',
  }
  const observation = {
    evaluations: 0,
    promotions: 0,
    adjustments: [] as unknown[],
    failEvaluation: false,
    rejectAdjustment: false,
    unexpectedRequests: [] as string[],
    pageErrors: [] as string[],
  }
  page.on('pageerror', (error) => observation.pageErrors.push(error.message))
  await page.addInitScript(() => localStorage.setItem('compileflow:language', 'en'))
  // Only the HTTP boundary is controlled. The actual page, hook, client and modal execute normally.
  await page.route(
    (url) => url.pathname.startsWith('/api/'),
    async (route) => {
      const request = route.request()
      const path = new URL(request.url()).pathname
      const reply = (json: unknown, status = 200) => route.fulfill({ status, json })
      if (path === '/api/execution-capabilities') {
        await reply({
          target: 'PROCESS',
          environment: 'PRODUCTION',
          admissionEnabled: true,
          previewEnabled: true,
          resultsEnabled: true,
          operatorEnabled: true,
          routeCompletion: 'LOCAL_EXECUTABLE',
        })
      } else if (path === '/api/deployment-routes') {
        await reply({
          processCode: current.processCode,
          alias: current.alias,
          stableVersion: 'v1',
          candidateVersion: 'v2',
          candidateWeightBps: current.canaryWeightBps,
          revision: current.routeRevision,
          updatedBy: current.createdBy,
          updatedAt: Date.parse(current.createdAt),
        })
      } else if (path === `/api/deployments/${current.id}`) {
        await reply(current)
      } else if (path === `/api/deployments/${current.id}/events`) {
        await reply({ data: [], hasMore: false, nextAfterSequence: null })
      } else if (path === `/api/deployments/${current.id}/canary/evaluate`) {
        observation.evaluations++
        if (observation.failEvaluation) {
          await reply(
            { code: 'METRICS_UNAVAILABLE', message: 'Metrics temporarily unavailable' },
            503
          )
        } else {
          const health: CanaryHealthEvaluationResponse = {
            deployment: { ...current },
            metricsScope: 'workbench_server',
            metricsSource: 'execution_logs',
            decision: 'healthy',
            reason: 'Canary metrics are within configured thresholds.',
            canary: { version: 'v2', samples: 30, failures: 0, errorRate: 0, p95DurationMs: 12 },
            baseline: { version: 'v1', samples: 50, failures: 0, errorRate: 0, p95DurationMs: 15 },
            thresholds: {
              lookbackMs: 600_000,
              minCanarySamples: 20,
              maxCanaryErrorRate: 0.05,
              maxCanaryP95Ms: 0,
            },
          }
          await reply(health)
        }
      } else if (path === `/api/deployments/${current.id}/canary` && request.method() === 'PUT') {
        observation.adjustments.push(request.postDataJSON())
        if (observation.rejectAdjustment) {
          current = { ...current, revision: '2', routeRevision: '3', canaryWeightBps: 5_000 }
          await reply(
            { code: 'REVISION_CONFLICT', message: 'Another operator changed the canary' },
            409
          )
        } else {
          await reply(current)
        }
      } else if (path === `/api/deployments/${current.id}/promote`) {
        observation.promotions++
        await reply({ ...current, status: 'completed' })
      } else {
        observation.unexpectedRequests.push(request.method() + ' ' + path)
        await reply({ code: 'UNEXPECTED_FIXTURE_REQUEST' }, 501)
      }
    }
  )
  await page.goto('/operate/deployments/' + current.id)
  await expect(page.getByRole('button', { name: /Evaluate health$/ })).toBeEnabled()
  return observation
}

async function expectUnevaluatedPromotion(page: Page) {
  await page.getByRole('button', { name: 'Promote to full traffic', exact: true }).click()
  const dialog = page.getByRole('dialog', { name: 'Confirm full rollout' })
  await expect(dialog).toBeVisible()
  await expect(dialog).toContainText(
    'The current candidate has not been evaluated. Promote it anyway?'
  )
  await page.screenshot({
    path: test.info().outputPath('unevaluated-promotion.png'),
    fullPage: true,
  })
  await dialog.getByRole('button', { name: 'Cancel', exact: true }).click()
  await expect(dialog).toBeHidden()
}

test('health UI contract: failed reevaluation cannot reuse a previous healthy decision', async ({
  page,
}) => {
  const observation = await installHealthFixture(page)
  await page.getByRole('button', { name: /Evaluate health$/ }).click()
  await expect(page.getByText(evaluatedReason, { exact: true })).toBeVisible()

  observation.failEvaluation = true
  await page.getByRole('button', { name: /Evaluate health$/ }).click()
  await expect(page.getByText('Could not evaluate canary health.', { exact: true })).toBeVisible()
  await expect(page.getByText(evaluatedReason, { exact: true })).toHaveCount(0)
  await expectUnevaluatedPromotion(page)

  expect(observation.evaluations).toBe(2)
  expect(observation.promotions).toBe(0)
  expect(observation.unexpectedRequests).toEqual([])
  expect(observation.pageErrors).toEqual([])
})

test('health UI contract: a conflict reload invalidates evidence from the previous revision', async ({
  page,
}) => {
  const observation = await installHealthFixture(page)
  await page.getByRole('button', { name: /Evaluate health$/ }).click()
  await expect(page.getByText(evaluatedReason, { exact: true })).toBeVisible()

  observation.rejectAdjustment = true
  await page.getByRole('button', { name: 'Adjust weight', exact: true }).click()
  await expect(page.getByText('Could not update the canary weight.', { exact: true })).toBeVisible()
  await expect(page.getByRole('slider')).toHaveAttribute('aria-valuenow', '5000')
  await expect(page.getByText(evaluatedReason, { exact: true })).toHaveCount(0)
  await expectUnevaluatedPromotion(page)

  expect(observation.adjustments).toEqual([{ weightBps: 1000, expectedRevision: '1' }])
  expect(observation.promotions).toBe(0)
  expect(observation.unexpectedRequests).toEqual([])
  expect(observation.pageErrors).toEqual([])
})
