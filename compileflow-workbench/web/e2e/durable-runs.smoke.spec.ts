import { expect, test } from '@playwright/test'

import type { components } from '../src/shared/contracts/generated/workbenchServerOpenApi'

test('Durable admission retains identity after an uncertain response and reads frozen source', async ({
  page,
}) => {
  let admittedId = ''
  let admissions = 0
  let resultReads = 0
  const now = '2026-10-14T12:00:00Z'
  const run = (): components['schemas']['DurableRunResponse'] => ({
    runId: admittedId,
    namespace: 'default',
    processCode: 'durable.smoke',
    version: 'v1',
    status: 'WAITING',
    control: { state: 'ACTIVE', revision: '0' },
    activeWork: {
      empty: false,
      waits: 0,
      timers: 1,
      effects: 0,
      runningEffects: 0,
      unknownEffects: 0,
      reviewRequiredEffects: 0,
    },
    availableAt: now,
    createdAt: now,
    updatedAt: now,
  })
  await page.route('**/api/execution-capabilities', (route) =>
    route.fulfill({
      json: {
        target: 'DURABLE',
        environment: 'PRODUCTION',
        admissionEnabled: true,
        previewEnabled: false,
        resultsEnabled: true,
        operatorEnabled: false,
        routeCompletion: 'AUTHORITY_VISIBLE',
      },
    })
  )
  await page.route('**/api/durable/**', async (route) => {
    const path = new URL(route.request().url()).pathname
    if (route.request().method() === 'POST') {
      admissions += 1
      const body = route.request().postDataJSON() as { runId: string; routing: { version: string } }
      admittedId = body.runId
      expect(body.routing).toEqual({ version: 'v1' })
      expect(page.url()).toContain(admittedId)
      // Admission succeeded, but the response did not reach the browser.
      await route.abort('failed')
    } else if (path.endsWith('/definition')) {
      await route.fulfill({
        json: {
          runId: admittedId,
          namespace: 'default',
          processCode: 'durable.smoke',
          version: 'v1',
          modelType: 'TBBPM',
          definitionDigest: 'a'.repeat(64),
          xml: '<bpm code="frozen.original"/>',
          aliasOrigin: {
            alias: 'production',
            revision: '7',
            target: 'STABLE',
            selectionReason: 'STABLE_ONLY',
            targetingPolicy: null,
          },
        } satisfies components['schemas']['DurableRunDefinitionResponse'],
      })
    } else if (path.endsWith('/timeline')) {
      await route.fulfill({
        json: {
          runId: admittedId,
          items: [{ sequence: '1', code: 'RUN_CREATED', recordedAt: now }],
          snapshotSequence: '1',
          nextCursor: null,
        } satisfies components['schemas']['DurableTimelineResponse'],
      })
    } else if (
      path.endsWith('/active-work') ||
      path.endsWith('/outbox') ||
      path.endsWith('/runs')
    ) {
      await route.fulfill({ json: { items: [], nextCursor: null } })
    } else if (path.endsWith('/result')) {
      resultReads += 1
      if (resultReads === 1) {
        await route.fulfill({ json: { runId: admittedId, outcome: 'NOT_COMPLETED' } })
      } else {
        await route.fulfill({
          contentType: 'application/json',
          body: `{"runId":"${admittedId}","outcome":"SUCCEEDED","output":{"large":9007199254740993,"amount":1.00}}`,
        })
      }
    } else {
      await route.fulfill({ json: run() })
    }
  })
  await page.goto('/operate/durable-runs?code=durable.smoke&version=v1')
  await page.getByRole('button', { name: '创建 Run', exact: true }).click()
  await expect(page.getByText('WAITING', { exact: true })).toBeVisible()
  await expect(page.getByRole('cell', { name: 'RUN_CREATED', exact: true })).toBeVisible()
  await expect(page.getByRole('button', { name: '暂停', exact: true })).toHaveCount(0)
  expect(admissions).toBe(1)
  expect(resultReads).toBe(0)
  await page.getByText('查看已存储的根流程定义和接收来源', { exact: true }).click()
  await expect(page.getByText('<bpm code="frozen.original"/>', { exact: true })).toBeVisible()
  await expect(page.getByText(/production · r7/)).toBeVisible()
  await page.getByRole('button', { name: '读取结果', exact: true }).click()
  await expect(page.getByText(/NOT_COMPLETED/)).toBeVisible()
  await page.getByRole('button', { name: '读取结果', exact: true }).click()
  await page.getByText(/· SUCCEEDED/).click()
  await expect(page.locator('pre').filter({ hasText: '9007199254740993' })).toHaveText(
    `{"runId":"${admittedId}","outcome":"SUCCEEDED","output":{"large":9007199254740993,"amount":1.00}}`
  )
  await page.reload()
  await expect(page.getByText('WAITING', { exact: true })).toBeVisible()
  await expect(page.getByRole('cell', { name: 'RUN_CREATED', exact: true })).toBeVisible()
  expect(admissions).toBe(1)
  expect(resultReads).toBe(2)
  await page.screenshot({ path: test.info().outputPath('durable-run.png'), fullPage: true })
})
