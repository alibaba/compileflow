import { readFile } from 'node:fs/promises'

import type { APIRequestContext } from '@playwright/test'
import { expect, test } from '@playwright/test'

import type { components } from '../../src/shared/contracts/generated/workbenchServerOpenApi'

import { apiHeaders, browserUrl, serverUrl } from './support/integrationRuntime'
import { failingProcessXml } from './support/markerProcess'
import { expectJson, postJson } from './support/workbenchApi'

type Schemas = components['schemas']
type Invocation = Schemas['AsyncInvocationResponse']

async function readInvocation(request: APIRequestContext, invocationId: string) {
  return expectJson<Invocation>(
    await request.get(`${serverUrl}/api/async-invocations/${invocationId}`, {
      headers: apiHeaders(),
    })
  )
}

async function deadLetter(request: APIRequestContext) {
  const code = `workbench.maintenance.confirm.${crypto.randomUUID()}`
  const draft = await postJson<Schemas['ProcessDefinitionResponse']>(request, '/api/processes', {
    code,
    name: 'Isolated maintenance acceptance',
    type: 'TBBPM',
    xml: failingProcessXml(code),
    tags: ['integration'],
  })
  const published = await postJson<Schemas['ProcessVersionResponse']>(
    request,
    `/api/processes/${code}/publish`,
    { expectedRevision: draft.revision },
    { 'Idempotency-Key': crypto.randomUUID() }
  )
  const deployed = await postJson<Schemas['DeploymentResponse']>(
    request,
    '/api/deployments',
    {
      processCode: code,
      version: published.version,
      alias: 'acceptance',
      expectedRouteRevision: '0',
      strategy: 'all_at_once',
    },
    { 'Idempotency-Key': crypto.randomUUID() }
  )
  expect(deployed.status).toBe('completed')
  const invocationId = `maintenance-${crypto.randomUUID()}`
  await postJson<Invocation>(request, `/api/processes/${code}/async-invocations`, {
    invocationId,
    params: { fail: true },
    routing: { version: published.version },
    maxAttempts: 1,
    retryDelayMs: 10,
  })
  await expect
    .poll(() => readInvocation(request, invocationId), {
      timeout: 30_000,
      intervals: [250, 500, 1000],
    })
    .toMatchObject({ status: 'dead_letter', redriveCount: 0, totalAttemptCount: 1 })
  return { code, invocationId, version: published.version }
}

test.beforeEach(async ({ page, request }) => {
  test.skip(
    process.env.COMPILEFLOW_E2E_ALLOW_MAINTENANCE !== 'true',
    'Run confirming global maintenance only against the dedicated acceptance database'
  )
  test.setTimeout(120_000)
  page.setDefaultTimeout(15_000)
  expect(browserUrl).toBeTruthy()
  const capabilities = await expectJson(
    await request.get(`${serverUrl}/api/execution-capabilities`, { headers: apiHeaders() })
  )
  expect(capabilities).toMatchObject({ target: 'PROCESS' })
  await page.addInitScript(() => localStorage.setItem('compileflow:language', 'en'))
})

test('real browser confirmation requeues deployment tasks and exact async redrive generations', async ({
  page,
  request,
}) => {
  const { code, invocationId, version } = await deadLetter(request)
  await page.goto(`${browserUrl}/operate/monitoring`)
  await page
    .getByRole('button', { name: 'Requeue dead-lettered deployment tasks', exact: true })
    .click()
  const deploymentDialog = page.getByRole('dialog', {
    name: 'Requeue all deployment dead letters?',
  })
  const deploymentResponse = page.waitForResponse(
    (response) =>
      response.request().method() === 'POST' &&
      new URL(response.url()).pathname === '/api/deployment-control/dead-letters/requeue'
  )
  await deploymentDialog.getByRole('button', { name: 'Confirm', exact: true }).click()
  const deploymentReceipt = await expectJson<Schemas['RequeueDeploymentDeadLettersResponse']>(
    await deploymentResponse
  )
  expect(deploymentReceipt.requeued).toBeGreaterThanOrEqual(0)
  expect(deploymentReceipt.requeuedAt).toBeTruthy()
  await expect(deploymentDialog).toBeHidden()
  await expect(
    page.getByText('Dead-lettered deployment tasks requeued', { exact: true })
  ).toBeVisible()

  await page
    .getByRole('button', { name: 'Requeue dead-lettered async invocations', exact: true })
    .click()
  const bulkDialog = page.getByRole('dialog', {
    name: /^Requeue these \d+ async invocation dead letters\?$/,
  })
  await expect(bulkDialog).toContainText(`${invocationId} · redrive generation 0`)
  const bulkResponse = page.waitForResponse(
    (response) =>
      response.request().method() === 'POST' &&
      new URL(response.url()).pathname === '/api/async-invocations/requeue-dead-letters'
  )
  await bulkDialog.getByRole('button', { name: 'Confirm', exact: true }).click()
  const receivedBulk = await bulkResponse
  expect(receivedBulk.request().postDataJSON()).toMatchObject({
    invocations: expect.arrayContaining([{ invocationId, expectedRedriveCount: 0 }]),
  })
  const bulkReceipt =
    await expectJson<Schemas['AsyncInvocationDeadLetterRequeueResponse']>(receivedBulk)
  expect(bulkReceipt.requeuedInvocationIds).toContain(invocationId)
  expect(bulkReceipt.conflictedInvocationIds).not.toContain(invocationId)
  await expect(bulkDialog).toBeHidden()
  await expect
    .poll(() => readInvocation(request, invocationId), {
      timeout: 30_000,
      intervals: [250, 500, 1000],
    })
    .toMatchObject({
      status: 'dead_letter',
      redriveCount: 1,
      totalAttemptCount: 2,
      routing: { effectiveVersion: version },
    })

  const filter = page.getByRole('searchbox', { name: 'Process code', exact: true })
  await filter.fill(code)
  await filter.press('Enter')
  const row = page.locator('tr').filter({ hasText: invocationId })
  await row.getByRole('button', { name: /View$/ }).click()
  const drawer = page.getByRole('dialog', { name: 'Async invocation detail', exact: true })
  await expect(drawer).toContainText(invocationId)
  await drawer.getByRole('button', { name: 'Requeue', exact: true }).click()
  const singleDialog = page.getByRole('dialog', { name: 'Requeue this dead-lettered invocation?' })
  await expect(singleDialog).toContainText(`${invocationId} · redrive generation 1`)
  const singleResponse = page.waitForResponse(
    (response) =>
      response.request().method() === 'POST' &&
      new URL(response.url()).pathname === `/api/async-invocations/${invocationId}/requeue`
  )
  await singleDialog.getByRole('button', { name: 'Confirm', exact: true }).click()
  const receivedSingle = await singleResponse
  expect(receivedSingle.request().postDataJSON()).toEqual({ expectedRedriveCount: 1 })
  expect((await expectJson<Invocation>(receivedSingle)).invocationId).toBe(invocationId)
  await expect(singleDialog).toBeHidden()
  await expect
    .poll(() => readInvocation(request, invocationId), {
      timeout: 30_000,
      intervals: [250, 500, 1000],
    })
    .toMatchObject({ status: 'dead_letter', redriveCount: 2, totalAttemptCount: 3 })
  const attempts = await expectJson<Schemas['AsyncInvocationAttemptListResponse']>(
    await request.get(`${serverUrl}/api/async-invocations/${invocationId}/attempts`, {
      headers: apiHeaders(),
    })
  )
  expect(attempts.data.map((attempt) => attempt.redriveCount)).toEqual([0, 1, 2])
  expect(attempts.data.every((attempt) => attempt.disposition === 'dead_lettered')).toBe(true)
  await page.screenshot({
    path: test.info().outputPath('confirmed-async-redrive.png'),
    fullPage: true,
  })
})

test('real log detail, filtered CSV download and bounded historical purge complete in the browser', async ({
  page,
  request,
}) => {
  const { code, invocationId } = await deadLetter(request)
  await page.goto(`${browserUrl}/operate/logs?keyword=${encodeURIComponent(invocationId)}`)
  const row = page.locator('tr').filter({ hasText: invocationId })
  await expect(row).toContainText(code)
  const detailResponse = page.waitForResponse(
    (response) =>
      response.request().method() === 'GET' &&
      /^\/api\/execution-logs\/[^/]+$/.test(new URL(response.url()).pathname)
  )
  await row.getByRole('button', { name: /View details$/ }).click()
  const detailReceipt = await expectJson<Schemas['ExecutionLogResponse']>(await detailResponse)
  expect(detailReceipt).toMatchObject({ processCode: code, invocationId, status: 'failed' })
  const detail = page.getByRole('dialog', { name: 'Log detail', exact: true })
  await expect(detail).toContainText(invocationId)
  await expect(detail).toContainText(detailReceipt.traceId)
  await detail.getByRole('button', { name: 'Close', exact: true }).click()

  const exportResponse = page.waitForResponse(
    (response) =>
      response.request().method() === 'POST' &&
      new URL(response.url()).pathname === '/api/execution-logs/export'
  )
  const downloadPromise = page.waitForEvent('download')
  await page.getByRole('button', { name: /Export$/ }).click()
  const exported = await exportResponse
  expect(exported.ok()).toBe(true)
  expect(exported.request().postDataJSON()).toMatchObject({ keyword: invocationId })
  expect(exported.headers()['content-type']).toContain('text/csv')
  const download = await downloadPromise
  const downloadPath = await download.path()
  expect(downloadPath).toBeTruthy()
  const csv = await readFile(downloadPath!, 'utf8')
  expect(csv).toContain(invocationId)
  expect(csv).toContain(code)
  expect(csv).toContain(detailReceipt.traceId)

  await page.getByRole('button', { name: /Purge logs$/ }).click()
  const purge = page.getByRole('dialog', { name: 'Purge historical execution logs', exact: true })
  const purgeResponse = page.waitForResponse(
    (response) =>
      response.request().method() === 'POST' &&
      new URL(response.url()).pathname === '/api/execution-logs/purge'
  )
  // Use the real default historical cutoff (30 days). This confirms the bounded
  // maintenance route without erasing the newly generated acceptance evidence.
  await purge.getByRole('button', { name: 'Purge logs', exact: true }).click()
  const purged = await purgeResponse
  const cutoff = purged.request().postDataJSON() as { before: string }
  expect(Date.parse(cutoff.before)).toBeLessThan(Date.now() - 29 * 86_400_000)
  const receipt = await expectJson<Schemas['PurgeExecutionLogsResponse']>(purged)
  expect(receipt.deletedCount).toBeGreaterThanOrEqual(0)
  expect(receipt.hasMore).toBe(false)
  await expect(purge).toBeHidden()
  await expect(row).toContainText(invocationId)
  await page.screenshot({
    path: test.info().outputPath('confirmed-log-maintenance.png'),
    fullPage: true,
  })
})
