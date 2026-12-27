import type { APIRequestContext, Page } from '@playwright/test'
import { expect, test } from '@playwright/test'

import type { components } from '../../src/shared/contracts/generated/workbenchServerOpenApi'
import { apiHeaders, browserUrl, serverUrl } from '../integration/support/integrationRuntime'
import { expectJson } from '../integration/support/workbenchApi'
import { exportDesignerXml } from '../journey-helpers'

type Schemas = components['schemas']
type Run = Schemas['DurableRunResponse']

function previewXml(code: string, wait: boolean) {
  return `<bpm code="${code}" name="Isolated preview acceptance">
  <start id="start" g="0,0,32,32"><transition to="work"/></start>
  ${wait ? '<waitTask id="work" name="Await callback" event="preview.ready" g="100,0,120,40"><transition to="end"/></waitTask>' : '<timerTask id="work" name="Short timer" duration="PT0.1S" g="100,0,120,40"><transition to="end"/></timerTask>'}
  <end id="end" g="280,0,32,32"/>
</bpm>`
}

async function getJson<T>(request: APIRequestContext, path: string): Promise<T> {
  return expectJson<T>(await request.get(`${serverUrl}${path}`, { headers: apiHeaders() }))
}

async function documentEvidence(page: Page, xml: string) {
  return page.evaluate((source) => {
    const document = new DOMParser().parseFromString(source, 'application/xml')
    const root = document.documentElement
    const work = root.querySelector('[id="work"]')
    return {
      root: root.localName,
      code: root.getAttribute('code'),
      name: root.getAttribute('name'),
      workType: work?.localName,
      duration: work?.getAttribute('duration'),
      event: work?.getAttribute('event'),
      startTarget: root.querySelector('start > transition')?.getAttribute('to'),
      workTarget: work?.querySelector('transition')?.getAttribute('to'),
    }
  }, xml)
}

async function openBuildPreview(page: Page, code: string, wait: boolean) {
  await page.goto(`${browserUrl}/build/designer?modelType=tbbpm&source=new`)
  const original = await documentEvidence(page, await exportDesignerXml(page))
  expect(original.root).toBe('bpm')
  expect(original.code).toBeTruthy()
  const currentCode = original.code!
  await page.locator('.header-more-btn').click()
  const chooser = page.waitForEvent('filechooser')
  await page.getByText('Import XML', { exact: true }).click()
  await (
    await chooser
  ).setFiles({
    name: `${code}.bpm`,
    mimeType: 'application/xml',
    buffer: Buffer.from(previewXml(code, wait)),
  })
  await expect(page.getByText('XML imported', { exact: true })).toBeVisible()
  const importedXml = await exportDesignerXml(page)
  const imported = await documentEvidence(page, importedXml)
  // Import replaces the document content while preserving its current workspace/Server identity.
  expect(imported).toMatchObject({
    root: 'bpm',
    code: currentCode,
    name: 'Isolated preview acceptance',
    workType: wait ? 'waitTask' : 'timerTask',
    startTarget: 'work',
    workTarget: 'end',
    ...(wait ? { event: 'preview.ready' } : { duration: 'PT0.1S' }),
  })
  expect(imported.code).not.toBe(code)
  await test.info().attach('imported-document-identity', {
    body: JSON.stringify({
      originalCode: currentCode,
      importedSourceCode: code,
      preservedCode: imported.code,
    }),
    contentType: 'application/json',
  })
  await page.getByRole('button', { name: 'Debug flow', exact: true }).click()
  await page
    .locator('.flow-debugger-mode-switch')
    .getByText('Server execution', { exact: true })
    .click()
  await expect(page.getByRole('button', { name: 'Start preview run', exact: true })).toBeEnabled()
  return { code: currentCode, xml: importedXml }
}

async function startPreview(page: Page, expectedCode?: string) {
  await page.getByRole('textbox', { name: 'Input JSON', exact: true }).fill('{}')
  const response = page.waitForResponse(
    (res) =>
      res.request().method() === 'POST' &&
      new URL(res.url()).pathname === '/api/durable/preview-runs'
  )
  await page.getByRole('button', { name: 'Start preview run', exact: true }).click()
  const received = await response
  expect(received.status()).toBe(202)
  const payload = received.request().postDataJSON() as {
    runId: string
    code: string
    modelType: 'TBBPM' | 'BPMN'
    xml: string
    params: unknown
  }
  expect(payload.params).toEqual({})
  const run = await expectJson<Run>(received)
  expect(run.runId).toBe(payload.runId)
  await test.info().attach('preview-run-identity', {
    body: JSON.stringify({
      runId: run.runId,
      processCode: payload.code,
      modelType: payload.modelType,
    }),
    contentType: 'application/json',
  })
  if (expectedCode) expect(payload.code).toBe(expectedCode)
  const link = page.getByRole('link', { name: run.runId, exact: true })
  await expect(link).toHaveAttribute('href', `/operate/durable-runs?runId=${run.runId}`)
  await expect(page.getByRole('button', { name: 'Start preview run', exact: true })).toBeDisabled()
  const fromDesigner = new URL(page.url()).pathname === '/build/designer'
  await link.click()
  if (fromDesigner) {
    const guard = page.getByRole('dialog', { name: 'Unsaved changes', exact: true })
    await expect(guard).toBeVisible()
    await guard.getByRole('button', { name: 'Save and leave', exact: true }).click()
    await expect(guard).toBeHidden()
  }
  await expect(page).toHaveURL(new RegExp(`runId=${run.runId}`))
  return { run, payload }
}

async function terminalResult(
  page: Page,
  request: APIRequestContext,
  runId: string,
  outcome: 'SUCCEEDED' | 'CANCELLED'
) {
  await expect
    .poll(async () => (await getJson<Run>(request, `/api/durable/runs/${runId}`)).status, {
      timeout: 75_000,
      intervals: [250, 500, 1000],
    })
    .toBe(outcome)
  const refresh = page.getByRole('button', { name: /Refresh$/ })
  await expect(refresh).not.toHaveClass(/ant-btn-loading/, { timeout: 45_000 })
  await refresh.click()
  await expect(refresh).not.toHaveClass(/ant-btn-loading/, { timeout: 45_000 })
  await expect(page.locator(`[data-status="${outcome}"]`)).toBeVisible()
  const response = page.waitForResponse(
    (res) =>
      res.request().method() === 'GET' &&
      new URL(res.url()).pathname === `/api/durable/runs/${runId}/result`
  )
  await page.getByRole('button', { name: 'Read result', exact: true }).click()
  const result = await expectJson<Schemas['DurableRunResultResponse']>(await response)
  expect(result).toMatchObject({ runId, outcome })
  const resultLabel = page.getByText(`Run result · ${outcome}`, { exact: true })
  await expect(resultLabel).toBeVisible()
  await resultLabel.click()
  const resultPanel = page.locator('.ant-collapse-item').filter({ has: resultLabel })
  await expect(resultPanel.locator('pre')).toBeVisible()
  expect(JSON.parse((await resultPanel.locator('pre').textContent())!)).toEqual(result)
}

test.beforeEach(async ({ page, request }) => {
  page.setDefaultTimeout(15_000)
  const capabilities = await getJson(request, '/api/execution-capabilities')
  expect(capabilities).toMatchObject({
    target: 'DURABLE',
    environment: 'PREVIEW',
    admissionEnabled: true,
    previewEnabled: true,
    resultsEnabled: true,
    operatorEnabled: true,
    routeCompletion: 'AUTHORITY_VISIBLE',
  })
  await page.addInitScript(() => localStorage.setItem('compileflow:language', 'en'))
})

test('Learn starts a real catalog example as a Durable preview Run', async ({ page, request }) => {
  const exampleId = 'learn.bpmn.branch-selection'
  const example = await getJson<Schemas['ExampleResponse']>(request, `/api/examples/${exampleId}`)
  await page.goto(`${browserUrl}/learn/examples/${exampleId}`)
  await page.getByRole('tab', { name: 'Run', exact: true }).click()
  const { run, payload } = await startPreview(page, exampleId)
  expect(payload.modelType).toBe('BPMN')
  expect(payload.xml).toBe(example.code)
  const definition = await getJson<Schemas['DurableRunDefinitionResponse']>(
    request,
    `/api/durable/runs/${run.runId}/definition`
  )
  expect(definition).toMatchObject({
    runId: run.runId,
    processCode: exampleId,
    modelType: 'BPMN',
    version: null,
  })
  await terminalResult(page, request, run.runId, 'SUCCEEDED')
  await page.screenshot({
    path: test.info().outputPath('learn-preview-succeeded.png'),
    fullPage: true,
  })
})

test('Build imports a real draft and previews it through the isolated Durable host', async ({
  page,
  request,
}) => {
  const code = `workbench.preview.timer.${crypto.randomUUID()}`
  const imported = await openBuildPreview(page, code, false)
  const { run, payload } = await startPreview(page, imported.code)
  expect(payload.xml).toBe(imported.xml)
  const definition = await getJson<Schemas['DurableRunDefinitionResponse']>(
    request,
    `/api/durable/runs/${run.runId}/definition`
  )
  expect(definition).toMatchObject({
    runId: run.runId,
    processCode: imported.code,
    modelType: 'TBBPM',
    xml: imported.xml,
    version: null,
  })
  expect(definition.aliasOrigin).toBeUndefined()
  await terminalResult(page, request, run.runId, 'SUCCEEDED')
  await page.screenshot({
    path: test.info().outputPath('build-preview-succeeded.png'),
    fullPage: true,
  })
})

test('an unfinished Build preview expires through the real backend reaper', async ({
  page,
  request,
}) => {
  const code = `workbench.preview.wait.${crypto.randomUUID()}`
  const browserCancellations: string[] = []
  page.on('request', (req) => {
    const path = new URL(req.url()).pathname
    if (req.method() === 'POST' && path.endsWith('/cancel')) browserCancellations.push(path)
  })
  const imported = await openBuildPreview(page, code, true)
  const { run, payload } = await startPreview(page, imported.code)
  expect(payload.xml).toBe(imported.xml)
  const definition = await getJson<Schemas['DurableRunDefinitionResponse']>(
    request,
    `/api/durable/runs/${run.runId}/definition`
  )
  expect(definition).toMatchObject({
    runId: run.runId,
    processCode: imported.code,
    xml: imported.xml,
    modelType: 'TBBPM',
    version: null,
  })
  await expect(page.getByRole('region', { name: 'Active work', exact: true })).toContainText(
    'preview.ready'
  )
  await page.screenshot({ path: test.info().outputPath('preview-waiting.png'), fullPage: true })
  // Acceptance host config: max-run-age=20s, sweep-interval=1s. No browser cancellation is submitted.
  await terminalResult(page, request, run.runId, 'CANCELLED')
  const work = await getJson<Schemas['DurablePageResponseDurableActiveWorkResponse']>(
    request,
    `/api/durable/runs/${run.runId}/active-work`
  )
  expect(work.items).toEqual([])
  const events = await getJson<Schemas['DurablePageResponseDurableOutboxResponse']>(
    request,
    `/api/durable/outbox?code=${encodeURIComponent(imported.code)}`
  )
  expect(events.items.find((event) => event.eventType === 'WAIT_COMMITTED')).toMatchObject({
    status: 'ABANDONED',
  })
  expect(browserCancellations).toEqual([])
  await page.screenshot({
    path: test.info().outputPath('preview-expired-cancelled.png'),
    fullPage: true,
  })
})
