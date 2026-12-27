import type { APIRequestContext, Page } from '@playwright/test'
import { expect, test } from '@playwright/test'

import type { components } from '../../src/shared/contracts/generated/workbenchServerOpenApi'

import { apiHeaders, browserUrl, serverUrl } from './support/integrationRuntime'
import { expectJson, postJson } from './support/workbenchApi'

type Schemas = components['schemas']
type Draft = Schemas['ProcessDefinitionResponse']
type Version = Schemas['ProcessVersionResponse']
type Run = Schemas['DurableRunResponse']

function timerDefinition(code: string, duration: string) {
  return `<bpm code="${code}">
  <start id="start" g="0,0,32,32"><transition to="cooldown"/></start>
  <timerTask id="cooldown" name="Cooldown" duration="${duration}" g="80,0,100,40"><transition to="end"/></timerTask>
  <end id="end" g="220,0,32,32"/>
</bpm>`
}

async function publish(request: APIRequestContext, code: string, draft: Draft) {
  return postJson<Version>(
    request,
    `/api/processes/${code}/publish`,
    { expectedRevision: draft.revision },
    { 'Idempotency-Key': crypto.randomUUID() }
  )
}

async function route(request: APIRequestContext, code: string, version: string, revision: string) {
  const deployment = await postJson<Schemas['DeploymentResponse']>(
    request,
    '/api/deployments',
    {
      processCode: code,
      version,
      alias: 'production',
      expectedRouteRevision: revision,
      strategy: 'all_at_once',
    },
    { 'Idempotency-Key': crypto.randomUUID() }
  )
  expect(deployment.status).toBe('completed')
  return deployment.routeRevision
}

async function readRun(request: APIRequestContext, runId: string) {
  return expectJson<Run>(
    await request.get(`${serverUrl}/api/durable/runs/${runId}`, { headers: apiHeaders() })
  )
}

async function control(page: Page, runId: string, action: 'pause' | 'resume', revision: string) {
  await page.getByRole('button', { name: action === 'pause' ? /^暂\s*停$/ : /^恢\s*复$/ }).click()
  const dialog = page.getByRole('dialog')
  await dialog.getByLabel('处置原因').fill(`Integration ${action}`)
  const response = page.waitForResponse(
    (res) =>
      res.request().method() === 'POST' &&
      new URL(res.url()).pathname === `/api/durable/runs/${runId}/${action}`
  )
  await dialog.getByRole('button', { name: /^(确\s*定|OK)$/ }).click()
  const result = await response
  expect(result.request().postDataJSON()).toMatchObject({
    expectedControlRevision: revision,
    reason: `Integration ${action}`,
  })
  const run = await expectJson<Run>(result)
  expect(run.runId).toBe(runId)
  await expect(dialog).toBeHidden()
  return run.control
}

test('bundled Durable host preserves Run authority across route changes and native recovery', async ({
  page,
  request,
}) => {
  expect(browserUrl, 'A bundled browser endpoint is required').toBeTruthy()
  test.setTimeout(90_000)
  page.setDefaultTimeout(15_000)
  const capabilities = await expectJson(
    await request.get(`${serverUrl}/api/execution-capabilities`, { headers: apiHeaders() })
  )
  expect(capabilities).toMatchObject({
    target: 'DURABLE',
    environment: 'PRODUCTION',
    admissionEnabled: true,
    previewEnabled: false,
    resultsEnabled: true,
    operatorEnabled: true,
    routeCompletion: 'AUTHORITY_VISIBLE',
  })
  const code = `workbench.durable.${crypto.randomUUID()}`
  const xml = timerDefinition(code, 'PT5M')
  const draft = await postJson<Draft>(request, '/api/processes', {
    code,
    name: 'Durable timer evidence',
    type: 'TBBPM',
    xml,
    tags: [],
  })
  const first = await publish(request, code, draft)
  const revision = await route(request, code, first.version, '0')

  const admissions: string[] = []
  const leakedCredentials: string[] = []
  const processEvidenceRequests: string[] = []
  page.on('request', (req) => {
    const path = new URL(req.url()).pathname
    if (path.startsWith('/api/') && req.headers()['x-api-key']) leakedCredentials.push(path)
    if (
      ['/api/monitoring', '/api/execution-logs', '/api/async-invocations'].some(
        (prefix) => path === prefix || path.startsWith(`${prefix}/`)
      )
    )
      processEvidenceRequests.push(path)
    if (path === '/api/durable/runs' && req.method() === 'POST') admissions.push(path)
  })
  await page.setViewportSize({ width: 1440, height: 900 })
  await page.goto(`${browserUrl}/operate`)
  const runLink = page.getByRole('link', { name: /执行与运行/ })
  await expect(runLink).toHaveAttribute('href', '/operate/durable-runs')
  await expect(page.locator('a[href="/operate/executions"]')).toHaveCount(0)
  await expect(page.locator('a[href="/operate/monitoring"]')).toHaveCount(0)
  await expect(page.locator('a[href="/operate/logs"]')).toHaveCount(0)
  await page.getByRole('button', { name: /打开全局搜索/ }).click()
  const search = page.getByRole('dialog')
  const quickRun = search.getByRole('button', { name: /执行与运行/ })
  await expect(quickRun).toBeVisible()
  await expect(search.getByRole('button', { name: /搜索执行日志|查看运行指标/ })).toHaveCount(0)
  await quickRun.click()
  await expect(page).toHaveURL(`${browserUrl}/operate/durable-runs`)

  // Bookmarks must respect the same ownership boundary as visible navigation.
  for (const path of ['/operate/monitoring', '/operate/logs']) {
    expect((await page.goto(`${browserUrl}${path}`))?.ok()).toBeTruthy()
    const main = page.getByRole('main')
    await expect(main.getByText('当前主机使用 Durable 执行。', { exact: true })).toBeVisible()
    const redirect = main.getByRole('link', { name: /执行与运行/ })
    await expect(redirect).toHaveAttribute('href', '/operate/durable-runs')
    await redirect.click()
    await expect(page).toHaveURL(`${browserUrl}/operate/durable-runs`)
  }
  expect(processEvidenceRequests).toEqual([])
  const form = page.getByRole('main').locator('form')
  await form.getByRole('button', { name: '选择已发布流程' }).click()
  const picker = page.getByRole('dialog', { name: '选择已发布流程' })
  await picker.getByRole('button', { name: code, exact: true }).click()
  await form.getByRole('button', { name: '选择已发布版本' }).click()
  await page
    .getByRole('dialog', { name: '选择已发布版本' })
    .getByRole('button', { name: first.version, exact: true })
    .click()
  await expect(form.getByLabel('版本或 Alias', { exact: true })).toHaveValue(first.version)
  await form.getByRole('radio', { name: 'Alias', exact: true }).check()
  await expect(form.getByLabel('版本或 Alias', { exact: true })).toHaveValue('')
  await form.getByLabel('版本或 Alias', { exact: true }).fill('production')
  await expect(form.getByLabel('版本或 Alias', { exact: true })).toHaveValue('production')
  expect(admissions).toEqual([])
  const admitted = page.waitForResponse(
    (res) =>
      res.request().method() === 'POST' && new URL(res.url()).pathname === '/api/durable/runs'
  )
  await form.getByRole('button', { name: '启动运行', exact: true }).click()
  const response = await admitted
  expect(response.status()).toBe(202)
  const run = await expectJson<Run>(response)
  const id = run.runId
  expect(run.version).toBe(first.version)
  expect(admissions).toHaveLength(1)
  expect(new URL(page.url()).searchParams.get('runId')).toBe(id)
  await expect
    .poll(() => readRun(request, id), { timeout: 15000 })
    .toMatchObject({ status: 'WAITING', activeWork: { timers: 1 } })
  await page.getByRole('button', { name: /^刷\s*新$/ }).click()
  await expect(page.getByText('WAITING', { exact: true }).first()).toBeVisible()
  await expect(
    page.getByRole('region', { name: '未完成工作' }).getByRole('row', { name: /cooldown/i })
  ).toBeVisible()
  await expect(page.getByRole('cell', { name: 'TIMER_COMMITTED', exact: true })).toBeVisible()
  await expect(page.getByRole('cell', { name: 'RUN_CREATED', exact: true })).toBeVisible()
  const paused = await control(page, id, 'pause', run.control.revision)
  expect(paused.state).toBe('PAUSED')
  const stale = await request.post(`${serverUrl}/api/durable/runs/${id}/resume`, {
    headers: apiHeaders(),
    data: { expectedControlRevision: run.control.revision, reason: 'stale revision' },
  })
  expect(stale.status()).toBe(409)
  await expect(page.getByText(`PAUSED · ${paused.revision}`, { exact: true })).toBeVisible()

  const replacementXml = timerDefinition(code, 'PT0.01S')
  const updated = await expectJson<Draft>(
    await request.put(`${serverUrl}/api/processes/${code}`, {
      headers: apiHeaders(),
      data: { name: draft.name, xml: replacementXml, tags: [], expectedRevision: draft.revision },
    })
  )
  const replacement = await publish(request, code, updated)
  expect(replacement.version).not.toBe(first.version)
  const newRevision = await route(request, code, replacement.version, revision)
  const frozen = await expectJson<Schemas['DurableRunDefinitionResponse']>(
    await request.get(`${serverUrl}/api/durable/runs/${id}/definition`, { headers: apiHeaders() })
  )
  expect(frozen).toMatchObject({
    runId: id,
    processCode: code,
    version: first.version,
    xml,
    aliasOrigin: { alias: 'production', revision },
  })
  await page.getByText('流程定义与来源', { exact: true }).click()
  await expect(page.locator('pre').filter({ hasText: 'PT5M' })).toBeVisible()
  const resumed = await control(page, id, 'resume', paused.revision)
  expect(resumed.state).toBe('ACTIVE')
  await expect(page.getByText(`ACTIVE · ${resumed.revision}`, { exact: true })).toBeVisible()
  await page.getByRole('button', { name: '读取结果', exact: true }).click()
  await expect(page.getByText(/运行结果 · NOT_COMPLETED/)).toBeVisible()

  const next = await postJson<Run>(request, '/api/durable/runs', {
    runId: crypto.randomUUID(),
    processCode: code,
    routing: { alias: 'production' },
    params: {},
  })
  expect(next.version).toBe(replacement.version)
  await expect
    .poll(() => readRun(request, next.runId), { timeout: 15000 })
    .toMatchObject({ status: 'SUCCEEDED' })
  const nextFrozen = await expectJson<Schemas['DurableRunDefinitionResponse']>(
    await request.get(`${serverUrl}/api/durable/runs/${next.runId}/definition`, {
      headers: apiHeaders(),
    })
  )
  expect(nextFrozen).toMatchObject({
    version: replacement.version,
    xml: replacementXml,
    aliasOrigin: { alias: 'production', revision: newRevision },
  })
  await page.goto(`${browserUrl}/operate/durable-runs?runId=${next.runId}`)
  await expect(page.getByText('SUCCEEDED', { exact: true }).first()).toBeVisible()
  await page.getByRole('button', { name: '读取结果', exact: true }).click()
  await expect(page.getByText(/运行结果 · SUCCEEDED/)).toBeVisible()
  await expect(page.getByRole('button', { name: /^暂\s*停$/ })).toHaveCount(0)
  expect(leakedCredentials).toEqual([])
  expect(processEvidenceRequests).toEqual([])
  expect(admissions).toHaveLength(1)
  // Keep this disposable fixture bounded, without altering the completed Run.
  await postJson(request, `/api/durable/runs/${id}/cancel`, {})
})
