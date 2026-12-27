import { expect, test } from '@playwright/test'

import type { components } from '../../src/shared/contracts/generated/workbenchServerOpenApi'

import { apiHeaders, browserUrl, serverUrl } from './support/integrationRuntime'
import { failingProcessXml } from './support/markerProcess'
import { expectJson, postJson } from './support/workbenchApi'

test('bundled Workbench monitors through the trusted edge and cancels global maintenance', async ({
  page,
  request,
}) => {
  test.skip(!browserUrl, 'COMPILEFLOW_E2E_BROWSER_URL is required for browser integration')
  test.setTimeout(60_000)

  const code = `workbench.maintenance.${crypto.randomUUID()}`
  const invocationId = `maintenance-${crypto.randomUUID()}`
  const draft = await postJson<components['schemas']['ProcessDefinitionResponse']>(
    request,
    '/api/processes',
    {
      code,
      name: 'Workbench Maintenance Cancellation Evidence',
      type: 'TBBPM',
      xml: failingProcessXml(code),
      tags: ['integration'],
    }
  )
  const published = await postJson<components['schemas']['ProcessVersionResponse']>(
    request,
    `/api/processes/${code}/publish`,
    { expectedRevision: draft.revision },
    { 'Idempotency-Key': crypto.randomUUID() }
  )
  const deployment = await postJson<components['schemas']['DeploymentResponse']>(
    request,
    '/api/deployments',
    {
      processCode: code,
      version: published.version,
      alias: 'production',
      expectedRouteRevision: '0',
      strategy: 'all_at_once',
    } satisfies components['schemas']['CreateDeploymentRequest'],
    { 'Idempotency-Key': crypto.randomUUID() }
  )
  expect(deployment.status).toBe('completed')
  await postJson(request, `/api/processes/${code}/async-invocations`, {
    invocationId,
    params: { fail: true },
    routing: { version: published.version },
    maxAttempts: 1,
    retryDelayMs: 10,
  })
  const readInvocation = async () =>
    expectJson<components['schemas']['AsyncInvocationResponse']>(
      await request.get(`${serverUrl}/api/async-invocations/${invocationId}`, {
        headers: apiHeaders(),
      })
    )
  await expect.poll(readInvocation, { timeout: 10_000 }).toMatchObject({
    invocationId,
    status: 'dead_letter',
    redriveCount: 0,
  })

  const apiPaths = new Set<string>()
  const maintenancePosts: string[] = []
  for (const path of [
    '/api/deployment-control/dead-letters/requeue',
    '/api/async-invocations/requeue-dead-letters',
  ]) {
    await page.route(
      (url) => url.pathname === path,
      async (route) => {
        if (route.request().method() !== 'POST') {
          await route.continue()
          return
        }
        maintenancePosts.push(path)
        await route.abort('blockedbyclient')
      }
    )
  }
  const browserCredentialLeaks: string[] = []
  const failedApiRequests: string[] = []
  const failedApiResponses: string[] = []
  let pendingApiRequests = 0
  let deploymentHealthResponses = 0
  let asyncHealthResponses = 0

  page.on('request', (request) => {
    const url = new URL(request.url())
    if (!url.pathname.startsWith('/api/')) return
    pendingApiRequests += 1
    apiPaths.add(url.pathname)
    if (request.headers()['x-api-key']) browserCredentialLeaks.push(url.pathname)
  })
  page.on('requestfinished', (request) => {
    if (new URL(request.url()).pathname.startsWith('/api/')) pendingApiRequests -= 1
  })
  page.on('requestfailed', (request) => {
    const path = new URL(request.url()).pathname
    if (!path.startsWith('/api/')) return
    pendingApiRequests -= 1
    failedApiRequests.push(`${request.failure()?.errorText ?? 'request failed'} ${path}`)
  })
  page.on('response', (response) => {
    const url = new URL(response.url())
    if (!url.pathname.startsWith('/api/')) return
    if (url.pathname === '/api/deployment-control/health' && response.ok()) {
      deploymentHealthResponses += 1
    }
    if (url.pathname === '/api/monitoring/async-invocations' && response.ok()) {
      asyncHealthResponses += 1
    }
    if (!response.ok()) failedApiResponses.push(`${response.status()} ${url.pathname}`)
  })

  const documentResponse = await page.goto(`${browserUrl}/operate/monitoring`)
  expect(documentResponse?.ok()).toBeTruthy()
  await expect(page.getByRole('heading', { level: 1, name: '监控' })).toBeVisible()
  await expect(page.getByText('部署任务投递中')).toBeVisible()
  await expect(page.getByText('异步调用重试队列（持久化）')).toBeVisible()

  await expect.poll(() => deploymentHealthResponses).toBeGreaterThan(0)
  await expect.poll(() => asyncHealthResponses).toBeGreaterThan(0)

  await page.getByRole('button', { name: '重新入队部署死信任务', exact: true }).click()
  const deploymentDialog = page
    .getByRole('dialog')
    .filter({ hasText: '确认重新入队全部部署死信任务？' })
  await expect(deploymentDialog).toBeVisible()
  await deploymentDialog.getByRole('button', { name: /取\s*消/ }).click()
  await expect(deploymentDialog).toBeHidden()

  const membersResponse = page.waitForResponse((response) => {
    const url = new URL(response.url())
    return (
      response.request().method() === 'GET' &&
      url.pathname === '/api/async-invocations' &&
      url.searchParams.get('status') === 'dead_letter' &&
      url.searchParams.get('pageSize') === '100'
    )
  })
  await page.getByRole('button', { name: '重新入队异步调用死信', exact: true }).click()
  const members = await expectJson<components['schemas']['AsyncInvocationListResponse']>(
    await membersResponse
  )
  expect(members.data).toEqual(
    expect.arrayContaining([expect.objectContaining({ invocationId, redriveCount: 0 })])
  )
  expect(members.data.every((invocation) => invocation.status === 'dead_letter')).toBe(true)
  const asyncDialog = page
    .getByRole('dialog')
    .filter({ hasText: `确认重新入队这 ${members.data.length} 条异步调用死信？` })
  await expect(asyncDialog).toBeVisible()
  await expect(asyncDialog.getByRole('listitem')).toHaveCount(members.data.length)
  for (const member of members.data) {
    await expect(
      asyncDialog.getByText(`${member.invocationId} · 重投代次 ${member.redriveCount}`, {
        exact: true,
      })
    ).toBeVisible()
  }
  await asyncDialog.getByRole('button', { name: /取\s*消/ }).click()
  await expect(asyncDialog).toBeHidden()
  expect(await readInvocation()).toMatchObject({
    invocationId,
    status: 'dead_letter',
    redriveCount: 0,
    currentAttemptCount: 1,
    totalAttemptCount: 1,
  })
  await expect.poll(() => pendingApiRequests).toBe(0)

  expect(maintenancePosts).toEqual([])
  expect(browserCredentialLeaks).toEqual([])
  expect(failedApiRequests).toEqual([])
  expect(failedApiResponses).toEqual([])
  expect([...apiPaths]).toEqual(
    expect.arrayContaining([
      '/api/deployment-control/health',
      '/api/async-invocations',
      '/api/monitoring/async-invocations',
      '/api/monitoring/deploy-runtime',
      '/api/monitoring/errors',
      '/api/monitoring/metrics',
      '/api/monitoring/top-processes',
      '/api/monitoring/trends',
      '/api/monitoring/version-distribution',
    ])
  )
})
