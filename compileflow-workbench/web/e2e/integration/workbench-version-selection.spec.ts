import type { APIRequestContext, Page } from '@playwright/test'
import { expect, test } from '@playwright/test'

import type { components } from '../../src/shared/contracts/generated/workbenchServerOpenApi'

import { apiHeaders, browserUrl, serverUrl } from './support/integrationRuntime'
import { markerBpmnProcessXml, markerProcessXml } from './support/markerProcess'
import { expectJson, postJson } from './support/workbenchApi'

type ProcessDraft = components['schemas']['ProcessDefinitionResponse']
type PublishedVersion = components['schemas']['ProcessVersionResponse']
type PublishedArtifact = components['schemas']['PublishedProcessVersionDetailResponse']
type DeploymentResult = components['schemas']['DeploymentResponse']
type ExecutionResult = components['schemas']['ProcessExecutionResponse']

function deferred() {
  let resolve!: () => void
  const promise = new Promise<void>((complete) => {
    resolve = complete
  })
  return { promise, resolve }
}

async function chooseOption(page: Page, value: string) {
  const option = page
    .locator('.ant-select-dropdown:visible .ant-select-item-option-content')
    .filter({ hasText: value })
  await expect(option).toHaveText(value)
  await expect(option).toBeVisible()
  await option.click()
}

async function createPublishedFlow(
  request: APIRequestContext,
  code: string,
  type: 'TBBPM' | 'BPMN',
  marker: string
) {
  const xml = type === 'BPMN' ? markerBpmnProcessXml(code, marker) : markerProcessXml(code, marker)
  const draft = await postJson<ProcessDraft>(request, '/api/processes', {
    code,
    name: code,
    type,
    xml,
    tags: ['integration'],
  })
  const version = await postJson<PublishedVersion>(
    request,
    '/api/processes/' + code + '/publish',
    { changelog: marker, expectedRevision: draft.revision },
    { 'Idempotency-Key': crypto.randomUUID() }
  )
  return { draft, version, xml }
}

async function openWizard(page: Page, code: string) {
  const response = page.waitForResponse(
    (result) => new URL(result.url()).pathname === '/api/processes/' + code + '/versions'
  )
  await page.goto(browserUrl + '/operate/deploy-wizard?processCode=' + encodeURIComponent(code))
  expect((await response).ok()).toBeTruthy()
}

async function reachConfirmation(page: Page) {
  await page.getByRole('button', { name: '下一步' }).click()
  await page.getByLabel('别名', { exact: true }).click()
  await chooseOption(page, '生产（PRODUCTION）')
  await page.getByRole('button', { name: '下一步' }).click()
}

function confirmationType(page: Page) {
  return page
    .locator('dt')
    .filter({ hasText: /^流程类型$/ })
    .locator('xpath=following-sibling::dd[1]')
}

async function expectReviewGeometry(page: Page) {
  const dialog = page.getByRole('dialog')
  await dialog.locator('[data-flow-preview="ready"]').waitFor()
  await expect(dialog).toHaveCSS('opacity', '1')
  await expect(dialog).toHaveCSS('transform', 'none')
  await expect
    .poll(() =>
      dialog.evaluate((modal) => {
        const preview = modal.querySelector('[data-flow-preview="ready"]')!
        const svg = preview.querySelector('svg')!
        const bounds = preview.getBoundingClientRect()
        const inside = (element: Element) => {
          const rect = element.getBoundingClientRect()
          return (
            rect.width > 0 &&
            rect.height > 0 &&
            rect.left >= bounds.left - 1 &&
            rect.top >= bounds.top - 1 &&
            rect.right <= bounds.right + 1 &&
            rect.bottom <= bounds.bottom + 1
          )
        }
        const nodes = [...svg.querySelectorAll('[data-element-id]')]
        return {
          horizontalOverflow: Math.max(0, modal.scrollWidth - modal.clientWidth),
          svgInsidePreview: inside(svg),
          nodeCount: nodes.length,
          clippedNodes: nodes
            .filter((node) => !inside(node))
            .map((node) => node.getAttribute('data-element-id')),
        }
      })
    )
    .toEqual({
      horizontalOverflow: 0,
      svgInsidePreview: true,
      nodeCount: 3,
      clippedNodes: [],
    })
}

function observeBrowser(page: Page) {
  const errors: string[] = []
  const credentialLeaks: string[] = []
  page.on('pageerror', (error) => errors.push(error.message))
  page.on('request', (request) => {
    if (new URL(request.url()).pathname.startsWith('/api/') && request.headers()['x-api-key']) {
      credentialLeaks.push(request.url())
    }
  })
  return { errors, credentialLeaks }
}

test.beforeEach(async ({ page }) => {
  test.skip(!browserUrl, 'COMPILEFLOW_E2E_BROWSER_URL is required for browser integration')
  await page.addInitScript(() => localStorage.setItem('compileflow:language', 'zh'))
})

test('keeps the chosen version metadata through delayed search, review and actual deployment', async ({
  page,
  request,
}) => {
  test.setTimeout(60_000)
  const observed = observeBrowser(page)
  const code = 'workbench.version-selection.' + crypto.randomUUID()
  const first = await createPublishedFlow(request, code, 'TBBPM', 'selected-v1')
  const draft = await expectJson<ProcessDraft>(
    await request.put(serverUrl + '/api/processes/' + code, {
      headers: apiHeaders(),
      data: {
        name: code,
        xml: markerProcessXml(code, 'searched-v2'),
        tags: ['integration'],
        expectedRevision: first.draft.revision,
      },
    })
  )
  const second = await postJson<PublishedVersion>(
    request,
    '/api/processes/' + code + '/publish',
    { expectedRevision: draft.revision },
    { 'Idempotency-Key': crypto.randomUUID() }
  )
  expect(second.version).not.toBe(first.version.version)

  const searched = deferred()
  const release = deferred()
  const searchUrl = (url: URL) =>
    url.pathname === '/api/processes/' + code + '/versions' &&
    url.searchParams.get('versionPrefix') === second.version
  await page.route(searchUrl, async (route) => {
    const response = await route.fetch()
    searched.resolve()
    await release.promise
    await route.fulfill({ response })
  })
  try {
    await openWizard(page, code)
    const selector = page.getByRole('combobox', { name: /版本/ })
    await selector.click()
    await selector.fill(second.version)
    await searched.promise
    await chooseOption(page, first.version.version)
    const replaced = page.waitForResponse((response) => searchUrl(new URL(response.url())))
    release.resolve()
    expect((await replaced).ok()).toBeTruthy()
    await reachConfirmation(page)
    await expect(confirmationType(page)).toHaveText('TBBPM')
    await page.screenshot({ path: test.info().outputPath('confirmation.png'), fullPage: true })

    await page.getByRole('button', { name: '审阅版本', exact: true }).click()
    const review = page.getByRole('dialog')
    await expect(review.getByLabel('已发布 XML 源码')).toHaveText(first.xml)
    expect(await review.getByLabel('已发布 XML 源码').textContent()).toBe(first.xml)
    await expectReviewGeometry(page)
    await review.screenshot({
      path: test.info().outputPath('published-source.png'),
      animations: 'disabled',
    })
    await expect(review).toContainText(first.version.version)
    await review.getByRole('button', { name: '关闭', exact: true }).click()

    const created = page.waitForResponse(
      (response) =>
        response.request().method() === 'POST' &&
        new URL(response.url()).pathname === '/api/deployments'
    )
    await page
      .locator('main')
      .getByRole('button', { name: /^(rocket\s*)?(立即部署|部署|Deploy now|Deploy)$/i })
      .click()
    const deployment = await expectJson<DeploymentResult>(await created)
    expect(deployment).toMatchObject({
      processCode: code,
      version: first.version.version,
      status: 'completed',
    })
    const executed = await postJson<ExecutionResult>(
      request,
      '/api/processes/' + code + '/execute',
      {
        invocationId: 'selected-version.' + crypto.randomUUID(),
        params: {},
        routing: { alias: 'production' },
      }
    )
    expect(executed).toMatchObject({
      success: true,
      result: { version_marker: 'selected-v1' },
      routing: { effectiveVersion: first.version.version },
    })
    expect(observed).toEqual({ errors: [], credentialLeaks: [] })
  } finally {
    release.resolve()
  }
})

test('isolates a different process while the previous version search is still returning', async ({
  page,
  request,
}) => {
  test.setTimeout(60_000)
  const observed = observeBrowser(page)
  const prefix = 'workbench.version-isolation.' + crypto.randomUUID()
  const first = await createPublishedFlow(request, prefix + '.first', 'TBBPM', 'first')
  const second = await createPublishedFlow(request, prefix + '.second', 'BPMN', 'second')
  const pending = deferred()
  const release = deferred()
  const searchUrl = (url: URL) =>
    url.pathname === '/api/processes/' + first.draft.code + '/versions' &&
    url.searchParams.get('versionPrefix') === first.version.version
  await page.route(searchUrl, async (route) => {
    const response = await route.fetch()
    pending.resolve()
    await release.promise
    await route.fulfill({ response })
  })
  try {
    await openWizard(page, first.draft.code)
    const versions = page.getByRole('combobox', { name: /版本/ })
    await versions.click()
    await chooseOption(page, first.version.version)
    await versions.fill(first.version.version)
    await pending.promise
    await page.getByRole('combobox', { name: /^\*?\s*流程$/ }).click()
    await chooseOption(page, second.draft.code)
    await expect(page.getByRole('button', { name: '下一步' })).toBeDisabled()
    const oldResponse = page.waitForResponse((response) => searchUrl(new URL(response.url())))
    release.resolve()
    expect((await oldResponse).ok()).toBeTruthy()
    await versions.click()
    await expect(
      page
        .locator('.ant-select-dropdown:visible .ant-select-item-option-content')
        .filter({ hasText: first.version.version })
    ).toHaveCount(0)
    await chooseOption(page, second.version.version)
    await reachConfirmation(page)
    await expect(confirmationType(page)).toHaveText('BPMN')
    await expect(page.locator('main')).toContainText(second.draft.code)
    await page.getByRole('button', { name: '审阅版本', exact: true }).click()
    await expect(page.getByRole('dialog').getByLabel('已发布 XML 源码')).toHaveText(second.xml)
    expect(await page.getByRole('dialog').getByLabel('已发布 XML 源码').textContent()).toBe(
      second.xml
    )
    expect(observed).toEqual({ errors: [], credentialLeaks: [] })
  } finally {
    release.resolve()
  }
})

test('shows an out-of-range Java Instant without losing the artifact on a narrow viewport', async ({
  page,
  request,
}) => {
  const observed = observeBrowser(page)
  const code = 'workbench.artifact-time.' + crypto.randomUUID()
  const published = await createPublishedFlow(request, code, 'TBBPM', 'timestamp')
  const createdAt = '+292278994-08-17T07:12:55.807Z'
  expect(Number.isNaN(Date.parse(createdAt))).toBe(true)
  const detailPath = '/api/published-processes/' + code + '/versions/' + published.version.version
  await page.route(
    (url) => url.pathname === detailPath,
    async (route) => {
      const response = await route.fetch()
      const artifact = (await response.json()) as PublishedArtifact
      await route.fulfill({ response, json: { ...artifact, createdAt } })
    }
  )
  await openWizard(page, code)
  await page.getByRole('combobox', { name: /版本/ }).click()
  await chooseOption(page, published.version.version)
  await reachConfirmation(page)
  await page.getByRole('button', { name: '审阅版本', exact: true }).click()
  const review = page.getByRole('dialog')
  await expect(review.getByText(createdAt, { exact: true })).toBeVisible()
  await expect(review.getByLabel('已发布 XML 源码')).toHaveText(published.xml)
  expect(await review.getByLabel('已发布 XML 源码').textContent()).toBe(published.xml)
  await expectReviewGeometry(page)
  await page.setViewportSize({ width: 390, height: 844 })
  await expect(review.getByText(createdAt, { exact: true })).toBeVisible()
  await expectReviewGeometry(page)
  await expect
    .poll(() => page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth))
    .toBe(true)
  await page.screenshot({
    path: test.info().outputPath('timestamp-mobile.png'),
    animations: 'disabled',
  })
  expect(observed).toEqual({ errors: [], credentialLeaks: [] })
})

test('keeps shared previews inside their frames on Home, Learn and Build at desktop and mobile widths', async ({
  page,
  request,
}) => {
  test.setTimeout(60_000)
  const observed = observeBrowser(page)
  await createPublishedFlow(
    request,
    'workbench.preview-layout.' + crypto.randomUUID(),
    'TBBPM',
    'layout'
  )
  const measurements: unknown[] = []
  for (const width of [1440, 390]) {
    await page.setViewportSize({ width, height: 900 })
    for (const path of ['/', '/learn', '/build']) {
      await page.goto(browserUrl + path)
      await expect(page.locator('[data-flow-preview="ready"]').first()).toBeVisible()
      await expect
        .poll(async () => {
          const result = await page.evaluate(() => {
            const frames = [...document.querySelectorAll('[data-flow-preview="ready"]')]
            return {
              width: innerWidth,
              pageOverflow: document.documentElement.scrollWidth - innerWidth,
              frames: frames.map((frame) => {
                const bounds = frame.getBoundingClientRect()
                const svg = frame.querySelector('svg')!.getBoundingClientRect()
                return {
                  width: bounds.width,
                  height: bounds.height,
                  svgWidth: svg.width,
                  svgHeight: svg.height,
                  fits:
                    svg.width > 0 &&
                    svg.height > 0 &&
                    svg.left >= bounds.left - 1 &&
                    svg.top >= bounds.top - 1 &&
                    svg.right <= bounds.right + 1 &&
                    svg.bottom <= bounds.bottom + 1,
                }
              }),
            }
          })
          measurements.push({ path, ...result })
          return {
            pageFits: result.pageOverflow <= 0,
            previewsFit: result.frames.length > 0 && result.frames.every((frame) => frame.fits),
          }
        })
        .toEqual({ pageFits: true, previewsFit: true })
      await page.screenshot({
        path: test.info().outputPath('preview-' + (path.slice(1) || 'home') + '-' + width + '.png'),
        animations: 'disabled',
      })
    }
  }
  await test.info().attach('shared-preview-geometry', {
    body: JSON.stringify(measurements, null, 2),
    contentType: 'application/json',
  })
  expect(observed).toEqual({ errors: [], credentialLeaks: [] })
})

const corruptions: Array<{ name: string; apply: (artifact: PublishedArtifact) => unknown }> = [
  { name: 'invalid digest', apply: (artifact) => ({ ...artifact, artifactDigest: 'invalid' }) },
  { name: 'blank publication time', apply: (artifact) => ({ ...artifact, createdAt: ' ' }) },
  { name: 'blank publisher', apply: (artifact) => ({ ...artifact, publishedBy: ' ' }) },
  {
    name: 'duplicate call site bindings',
    apply: (artifact) => {
      const binding = {
        callSiteId: 'child',
        namespace: 'default',
        processCode: 'child',
        version: 'v1',
      }
      return { ...artifact, callBindings: [binding, binding] }
    },
  },
]

for (const corruption of corruptions) {
  test(
    'rejects ' + corruption.name + ' and retries the same exact published version',
    async ({ page, request }) => {
      const observed = observeBrowser(page)
      const code = 'workbench.artifact-validation.' + crypto.randomUUID()
      const published = await createPublishedFlow(request, code, 'TBBPM', 'immutable')
      const detailPath =
        '/api/published-processes/' + code + '/versions/' + published.version.version
      const detailRequests: string[] = []
      let corruptNext = true
      await page.route(
        (url) => url.pathname === detailPath,
        async (route) => {
          detailRequests.push(new URL(route.request().url()).pathname)
          const response = await route.fetch()
          if (corruptNext) {
            corruptNext = false
            const artifact = (await response.json()) as PublishedArtifact
            await route.fulfill({ response, json: corruption.apply(artifact) })
          } else {
            await route.fulfill({ response })
          }
        }
      )
      await openWizard(page, code)
      await page.getByRole('combobox', { name: /版本/ }).click()
      await chooseOption(page, published.version.version)
      await reachConfirmation(page)
      await page.getByRole('button', { name: '审阅版本', exact: true }).click()
      const review = page.getByRole('dialog')
      await expect(review).toContainText('无法读取或确认此版本的内容，请重试。')
      await expect(review.getByLabel('已发布 XML 源码')).toHaveCount(0)
      await review.getByRole('button', { name: /重\s*试/ }).click()
      await expect(review.getByLabel('已发布 XML 源码')).toHaveText(published.xml)
      expect(await review.getByLabel('已发布 XML 源码').textContent()).toBe(published.xml)
      await expect(review.getByLabel('流程图（只读）')).toBeVisible()
      expect(detailRequests).toEqual([detailPath, detailPath])
      expect(observed).toEqual({ errors: [], credentialLeaks: [] })
    }
  )
}
