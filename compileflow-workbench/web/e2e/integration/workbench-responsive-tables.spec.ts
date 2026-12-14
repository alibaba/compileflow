import { expect, test, type BrowserContext, type Locator, type Page } from '@playwright/test'

const runId = '4d5f0ecf-37c0-454a-8fce-501f0d7b731e'
const recordedAt = '2026-12-11T12:00:00Z'
const log = {
  id: 'responsive-log',
  invocationId: '9cc0f9f6-783a-4a9f-b97c-82d70d9922a3',
  processCode: 'marketing-checkout-discount-dispatch',
  traceId: 'responsive-log-trace',
  status: 'failed',
  startTime: recordedAt,
  endTime: '2026-12-11T12:00:01Z',
  durationMs: 1000,
  namespace: 'default',
  effectiveVersion: 'release-2026.12.11',
  routingSource: 'version',
}
const run = {
  runId,
  namespace: 'default',
  processCode: log.processCode,
  version: log.effectiveVersion,
  status: 'WAITING',
  control: { state: 'ACTIVE', revision: '0' },
  activeWork: {
    waits: 1,
    timers: 0,
    effects: 0,
    runningEffects: 0,
    unknownEffects: 0,
    reviewRequiredEffects: 0,
  },
  availableAt: recordedAt,
  createdAt: recordedAt,
  updatedAt: recordedAt,
}

async function installReadOnlyFixtures(context: BrowserContext, target: 'PROCESS' | 'DURABLE') {
  const blockedWrites: string[] = []
  const detailReads: string[] = []
  await context.addInitScript(() => localStorage.setItem('compileflow:language', 'en'))
  await context.route('**/api/**', async (route) => {
    const request = route.request()
    const pathname = new URL(request.url()).pathname
    if (!['GET', 'HEAD', 'OPTIONS'].includes(request.method())) {
      blockedWrites.push(request.method() + ' ' + pathname)
      await route.abort()
      return
    }
    if (pathname === '/api/execution-capabilities') {
      await route.fulfill({
        json: {
          target,
          environment: 'PREVIEW',
          admissionEnabled: false,
          previewEnabled: true,
          resultsEnabled: true,
          operatorEnabled: true,
          routeCompletion: 'AUTHORITY_VISIBLE',
        },
      })
    } else if (pathname === '/api/execution-logs') {
      await route.fulfill({ json: { data: [log], total: 1, page: 1, pageSize: 20 } })
    } else if (pathname === '/api/execution-logs/' + log.id) {
      detailReads.push(log.id)
      await route.fulfill({ json: log })
    } else if (pathname === '/api/durable/runs') {
      await route.fulfill({ json: { items: [run], nextCursor: null } })
    } else if (pathname === '/api/durable/outbox') {
      await route.fulfill({
        json: {
          items: [
            {
              runId,
              processCode: run.processCode,
              eventId: 'responsive-outbox-event',
              eventType: 'WAIT_COMMITTED',
              status: 'PENDING',
              revision: '0',
              attemptCount: 3,
              createdAt: recordedAt,
            },
          ],
          nextCursor: null,
        },
      })
    } else {
      await route.continue()
    }
  })
  return { blockedWrites, detailReads }
}

async function scrollTableToEnd(table: Locator) {
  const content = table.locator('.ant-table-content')
  await expect(content).toHaveCSS('overflow-x', 'auto')
  await content.evaluate((element) => {
    element.scrollLeft = element.scrollWidth
  })
  return content
}

async function expectInsideViewport(
  page: Page,
  table: Locator,
  target: Locator,
  width: number,
  compact = false
) {
  await expect(target).toBeVisible()
  const bounds = await target.boundingBox()
  expect(bounds).not.toBeNull()
  expect(bounds!.x).toBeGreaterThanOrEqual(0)
  expect(bounds!.x + bounds!.width).toBeLessThanOrEqual(width)
  const documentWidth = await page.evaluate(() => document.documentElement.scrollWidth)
  expect(documentWidth).toBe(width)
  if (compact) {
    return { width, documentWidth, target: bounds }
  }
  const scroll = await table.locator('.ant-table-content').evaluate((element) => ({
    clientWidth: element.clientWidth,
    scrollWidth: element.scrollWidth,
    scrollLeft: element.scrollLeft,
    overflowX: getComputedStyle(element).overflowX,
  }))
  return { width, documentWidth, target: bounds, scroll }
}

for (const width of [390, 768, 1440]) {
  test(`log details remain reachable after table scrolling at ${width}px`, async ({
    context,
    page,
  }, testInfo) => {
    await page.setViewportSize({ width, height: 900 })
    const evidence = await installReadOnlyFixtures(context, 'PROCESS')
    await page.goto('/operate/logs')
    const table = page.locator('.ant-table')
    await expect(table).toContainText(log.invocationId)
    const content = await scrollTableToEnd(table)
    if (width < 1000) {
      expect(await content.evaluate((element) => element.scrollLeft)).toBeGreaterThan(0)
    }
    const detail = table.getByRole('button', { name: /View details$/ })
    const layout = await expectInsideViewport(page, table, detail, width)
    await page.screenshot({ path: testInfo.outputPath(`logs-${width}.png`), fullPage: true })
    await detail.click()
    const dialog = page.getByRole('dialog')
    await expect(dialog).toContainText(log.invocationId)
    await expect(dialog).toContainText(log.traceId)
    expect(evidence.detailReads).toEqual([log.id])
    expect(evidence.blockedWrites).toEqual([])
    await testInfo.attach('logs-layout.json', {
      body: JSON.stringify({ layout, ...evidence }, null, 2),
      contentType: 'application/json',
    })
  })

  test(`Durable run facts and Outbox actions remain reachable at ${width}px`, async ({
    context,
    page,
  }, testInfo) => {
    await page.setViewportSize({ width, height: 900 })
    const evidence = await installReadOnlyFixtures(context, 'DURABLE')
    await page.goto('/operate/durable-runs')
    const compact = width < 768
    const records = (name: string) => {
      const panel = page.getByRole('tabpanel', { name, exact: true })
      return compact ? panel.getByRole('list', { name, exact: true }) : panel.locator('.ant-table')
    }
    const runs = records('Durable Runs')
    await expect(runs).toContainText(runId)
    if (!compact) await scrollTableToEnd(runs)
    const runsLayout = await expectInsideViewport(
      page,
      runs,
      compact
        ? runs.getByText(recordedAt, { exact: true })
        : runs.getByRole('cell', { name: recordedAt, exact: true }),
      width,
      compact
    )
    await page.screenshot({ path: testInfo.outputPath(`runs-${width}.png`), fullPage: true })

    await page.getByRole('tab', { name: 'Outbox', exact: true }).click()
    const outbox = records('Outbox')
    await expect(outbox).toContainText(runId)
    if (!compact) await scrollTableToEnd(outbox)
    const resolve = outbox.getByRole('button', { name: 'Reconcile and resolve', exact: true })
    const outboxLayout = await expectInsideViewport(page, outbox, resolve, width, compact)
    await page.screenshot({ path: testInfo.outputPath(`outbox-${width}.png`), fullPage: true })
    await resolve.click()
    const dialog = page.getByRole('dialog', { name: 'Reconcile and resolve', exact: true })
    await expect(dialog).toBeVisible()
    await dialog.getByRole('button', { name: 'Cancel', exact: true }).click()
    expect(evidence.blockedWrites).toEqual([])
    await testInfo.attach('durable-layout.json', {
      body: JSON.stringify({ runsLayout, outboxLayout, ...evidence }, null, 2),
      contentType: 'application/json',
    })
  })
}
