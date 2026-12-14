import { expect, test, type Page } from '@playwright/test'

import type { components } from '../src/shared/contracts/generated/workbenchServerOpenApi'

async function serveDurableRuns(page: Page, reviewedRunId?: string) {
  let admittedId = reviewedRunId ?? ''
  let detailReads = 0
  const now = '2026-11-30T06:00:00Z'
  const run = (runId: string): components['schemas']['DurableRunResponse'] => ({
    runId,
    namespace: 'default',
    processCode: 'durable.navigation',
    version: 'v1',
    status: 'WAITING',
    control: { state: 'ACTIVE', revision: '0' },
    activeWork: {
      empty: false,
      waits: 0,
      timers: 1,
      effects: reviewedRunId ? 2 : 0,
      runningEffects: 0,
      unknownEffects: reviewedRunId ? 2 : 0,
      reviewRequiredEffects: reviewedRunId ? 2 : 0,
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
        operatorEnabled: Boolean(reviewedRunId),
        routeCompletion: 'AUTHORITY_VISIBLE',
      },
    })
  )
  await page.route('**/api/durable/**', async (route) => {
    const path = new URL(route.request().url()).pathname
    if (route.request().method() === 'POST') {
      admittedId = (route.request().postDataJSON() as { runId: string }).runId
      await route.fulfill({ json: run(admittedId) })
    } else if (path.endsWith('/runs')) {
      await route.fulfill({
        json: {
          items: Array.from({ length: 12 }, (_, index) =>
            run(`00000000-0000-4000-8000-${String(index).padStart(12, '0')}`)
          ),
          nextCursor: null,
        },
      })
    } else if (path.endsWith('/timeline')) {
      await route.fulfill({
        json: {
          runId: admittedId,
          snapshotSequence: '20',
          items: Array.from({ length: 20 }, (_, index) => ({
            sequence: String(index + 1),
            code: index === 0 ? 'RUN_CREATED' : 'TIMER_COMMITTED',
            recordedAt: now,
          })),
          nextCursor: null,
        } satisfies components['schemas']['DurableTimelineResponse'],
      })
    } else if (path.endsWith('/definition')) {
      await route.fulfill({
        json: {
          runId: admittedId,
          namespace: 'default',
          processCode: 'durable.navigation',
          version: 'v1',
          modelType: 'TBBPM',
          definitionDigest: 'a'.repeat(64),
          xml: '<bpm code="durable.navigation"/>',
        } satisfies components['schemas']['DurableRunDefinitionResponse'],
      })
    } else if (path.endsWith('/active-work') && reviewedRunId) {
      await route.fulfill({
        json: {
          items: [0, 1].map((index) => ({
            kind: 'EFFECT',
            effect: {
              effectId: `review-effect-${index}`,
              frontierId: `review-frontier-${index}`,
              elementId: 'charge',
              occurrenceSequence: String(index + 1),
              status: 'UNKNOWN',
              dispatchAttempts: 1,
              reconcileAttempts: 0,
              reviewRevision: (9007199254740993n + BigInt(index)).toString(),
              reviewRequiredAt: now,
              reviewReason: 'UNKNOWN',
            },
          })),
          nextCursor: null,
        },
      })
    } else if (path.endsWith('/active-work') || path.endsWith('/outbox')) {
      await route.fulfill({ json: { items: [], nextCursor: null } })
    } else {
      detailReads += 1
      await route.fulfill({ json: run(admittedId) })
    }
  })
  return { detailReads: () => detailReads }
}

test.use({ viewport: { width: 1280, height: 720 } })

test('opening a newly admitted Run starts at its heading and refreshing preserves reading position', async ({
  page,
}) => {
  const fixture = await serveDurableRuns(page)
  await page.goto('/operate/durable-runs?code=durable.navigation&version=v1')
  await expect(page.locator('.ant-table-tbody > tr[data-row-key]')).toHaveCount(12)
  const create = page.getByRole('button', { name: '启动运行', exact: true })
  await create.scrollIntoViewIfNeeded()
  expect(await page.evaluate(() => window.scrollY)).toBeGreaterThan(200)
  await create.click()
  await expect(page.getByRole('cell', { name: 'RUN_CREATED', exact: true })).toBeVisible()
  const heading = page.getByRole('heading', { name: '持久化运行', exact: true })
  await expect.poll(() => page.evaluate(() => window.scrollY)).toBe(0)
  const headingTop = await heading.evaluate((element) => element.getBoundingClientRect().top)
  const breadcrumbBottom = await page
    .locator('.ant-breadcrumb')
    .evaluate((element) => element.getBoundingClientRect().bottom)
  expect(headingTop).toBeGreaterThan(breadcrumbBottom)
  await page.screenshot({
    path: test.info().outputPath('new-run-heading.png'),
    fullPage: false,
    animations: 'disabled',
  })

  await page.evaluate(() => window.scrollTo({ top: 150, behavior: 'instant' }))
  await expect.poll(() => page.evaluate(() => window.scrollY)).toBe(150)
  const previousReads = fixture.detailReads()
  await page.getByRole('button', { name: /^刷\s*新$/ }).click()
  await expect.poll(fixture.detailReads).toBeGreaterThan(previousReads)
  await expect(page.getByRole('cell', { name: 'RUN_CREATED', exact: true })).toBeVisible()
  await expect.poll(() => page.evaluate(() => window.scrollY)).toBe(150)
})

test('filtering the Run list preserves its current reading position', async ({ page }) => {
  await serveDurableRuns(page)
  await page.goto('/operate/durable-runs?code=durable.navigation&version=v1')
  await expect(page.locator('.ant-table-tbody > tr[data-row-key]')).toHaveCount(12)
  await page.evaluate(() => window.scrollTo({ top: 120, behavior: 'instant' }))
  await page.locator('input[aria-label="流程编码"]').fill('durable.filtered')
  await expect(page.locator('.ant-table-tbody > tr[data-row-key]')).toHaveCount(12)
  await expect.poll(() => page.evaluate(() => window.scrollY)).toBe(120)
})

test('run review navigation exposes the exact Effect without horizontal scrolling on mobile', async ({
  page,
}, testInfo) => {
  const runId = '5296dccf-5a13-4aef-929c-271f5dce4872'
  await serveDurableRuns(page, runId)
  await page.setViewportSize({ width: 390, height: 844 })
  await page.emulateMedia({ reducedMotion: 'reduce' })
  await page.goto('/operate/durable-runs?runId=' + runId)
  const url = page.url()
  const navigation = page.getByRole('navigation', { name: '运行详情导航', exact: true })
  const jump = navigation.getByRole('button', { name: /未完成工作.*待人工核实 2 项/ })
  await expect(jump).toBeVisible()
  await jump.click()
  const sectionId = await jump.getAttribute('aria-controls')
  const section = page.locator(`[id="${sectionId}"]`)
  await expect(section).toBeFocused()
  await expect(page).toHaveURL(url)
  await expect
    .poll(() => section.evaluate((element) => element.getBoundingClientRect().top))
    .toBeGreaterThanOrEqual(80)
  const work = section.getByRole('region', { name: '未完成工作', exact: true })
  await expect(work.getByRole('heading', { name: '未完成工作', exact: true })).toBeInViewport()
  const list = work.getByRole('list')
  await expect(list).toBeVisible()
  await expect(work.locator('table')).toHaveCount(0)
  await expect(list.getByRole('listitem')).toHaveCount(2)
  await expect(
    list.getByRole('button', { name: '核实并处置', exact: true }).first()
  ).toBeInViewport()
  await expect
    .poll(() => list.evaluate((element) => element.scrollWidth <= element.clientWidth + 1))
    .toBe(true)
  await page.screenshot({
    path: testInfo.outputPath('mobile-review-list.png'),
    animations: 'disabled',
  })
  const second = list.getByRole('listitem').filter({ hasText: 'review-effect-1' })
  await second.getByRole('button', { name: '核实并处置', exact: true }).click()
  const dialog = page.getByRole('dialog', { name: '核实并处置' })
  await expect(dialog.getByText(runId, { exact: true })).toBeVisible()
  await expect(dialog.getByText('review-effect-1', { exact: true })).toBeVisible()
  await expect(dialog.getByText('9007199254740994', { exact: true })).toBeVisible()
  await expect(dialog.getByText('review-effect-0', { exact: true })).toHaveCount(0)
  await dialog.getByRole('button', { name: /取\s*消|Cancel/ }).click()
  await expect(dialog).toBeHidden()
  await page.setViewportSize({ width: 1440, height: 900 })
  await expect(work.getByRole('row').filter({ hasText: 'review-effect-1' })).toBeVisible()
  await expect(list).toHaveCount(0)
  await expect(page).toHaveURL(url)
})

test('late execution diagram loading keeps the selected work actions in view', async ({ page }) => {
  test.setTimeout(60_000)
  const runId = '5296dccf-5a13-4aef-929c-271f5dce4872'
  let heldRequests = 0
  let release!: () => void
  const pendingModule = new Promise<void>((resolve) => {
    release = resolve
  })
  await page.route('**/*DurableRunLens*', async (route) => {
    if (!/\.(?:tsx|js)$/.test(new URL(route.request().url()).pathname)) {
      await route.continue()
      return
    }
    const response = await route.fetch()
    heldRequests += 1
    await pendingModule
    await route.fulfill({ response })
  })
  try {
    await serveDurableRuns(page, runId)
    await page.setViewportSize({ width: 390, height: 844 })
    await page.emulateMedia({ reducedMotion: 'reduce' })
    await page.goto('/operate/durable-runs?runId=' + runId, { waitUntil: 'domcontentloaded' })
    const navigation = page.getByRole('navigation', { name: '运行详情导航', exact: true })
    const jump = navigation.getByRole('button', { name: /未完成工作.*待人工核实 2 项/ })
    await expect(jump).toBeVisible()
    await expect.poll(() => heldRequests).toBeGreaterThan(0)
    await jump.click()
    const sectionId = await jump.getAttribute('aria-controls')
    const section = page.locator('[id="' + sectionId + '"]')
    const heading = section.getByRole('heading', { name: '未完成工作', exact: true })
    const action = section.getByRole('button', { name: '核实并处置', exact: true }).first()
    await expect(heading).toBeInViewport()
    await expect(action).toBeInViewport()
    const initialTop = await section.evaluate((element) => element.getBoundingClientRect().top)
    release()
    await expect(page.locator('[id$="-lens"] [class*="_body_"]')).toBeVisible()
    await expect(section).toBeFocused()
    await expect(heading).toBeInViewport()
    await expect(action).toBeInViewport()
    await expect
      .poll(() =>
        section.evaluate(
          (element, top) => Math.abs(element.getBoundingClientRect().top - top),
          initialTop
        )
      )
      .toBeLessThan(2)
  } finally {
    release()
  }
})

test('mobile Run, Outbox and event records keep full identities and reachable actions', async ({
  page,
}, testInfo) => {
  const id = '5296dccf-5a13-4aef-929c-271f5dce4872'
  const code = 'order.fulfillment.reconcile.external.payment.' + 'long_name_'.repeat(5)
  const now = '2026-12-12T01:00:00Z'
  const events = [0, 1].map((index) => ({
    runId: id,
    processCode: code,
    eventId: 'delivery-' + index + '-' + '1234567890'.repeat(4),
    eventType: 'WAIT_COMMITTED',
    status: 'PENDING',
    revision: (9007199254740993n + BigInt(index)).toString(),
    attemptCount: index + 2,
    createdAt: now,
  }))
  const run = {
    runId: id,
    namespace: 'default',
    processCode: code,
    version: 'v1',
    status: 'WAITING',
    control: { state: 'ACTIVE', revision: '2' },
    activeWork: {
      empty: false,
      waits: 1,
      timers: 0,
      effects: 0,
      runningEffects: 0,
      unknownEffects: 0,
      reviewRequiredEffects: 0,
    },
    createdAt: now,
    updatedAt: now,
    availableAt: now,
  }
  await serveDurableRuns(page, id)
  await page.route('**/api/durable/**', async (route) => {
    const path = new URL(route.request().url()).pathname
    if (route.request().method() === 'GET' && path.endsWith('/runs')) {
      await route.fulfill({ json: { items: [run], nextCursor: null } })
    } else if (route.request().method() === 'GET' && path.endsWith('/outbox')) {
      await route.fulfill({ json: { items: events, nextCursor: null } })
    } else if (path.endsWith('/timeline')) {
      await route.fulfill({
        json: {
          runId: id,
          snapshotSequence: '9007199254740994',
          items: [
            { sequence: '9007199254740993', code: 'RUN_CREATED', recordedAt: now },
            { sequence: '9007199254740994', code: 'EFFECT_REVIEW_REQUIRED', recordedAt: now },
          ],
          nextCursor: null,
        },
      })
    } else if (path.endsWith('/runs/' + id)) {
      await route.fulfill({ json: run })
    } else {
      await route.fallback()
    }
  })

  await page.setViewportSize({ width: 390, height: 844 })
  await page.emulateMedia({ reducedMotion: 'reduce' })
  await page.goto('/operate/durable-runs')
  const runList = page.getByRole('list', { name: '持久化运行', exact: true })
  await expect(runList.getByText(id, { exact: true })).toBeVisible()
  await expect(runList.getByText('等待中', { exact: true })).toBeVisible()
  const fit = (list: ReturnType<Page['getByRole']>) =>
    expect
      .poll(() =>
        list.evaluate((el) =>
          [el, ...el.querySelectorAll('li, dd, strong')].every(
            (item) => item.scrollWidth <= item.clientWidth + 1 || item.clientWidth === 0
          )
        )
      )
      .toBe(true)
  await fit(runList)
  await runList.screenshot({ path: testInfo.outputPath('mobile-runs.png'), animations: 'disabled' })
  await runList.getByRole('link', { name: code, exact: true }).click()
  await expect(page).toHaveURL(new RegExp('runId=' + id))
  const timeline = page.getByRole('region', { name: '运行事件', exact: true })
  const timelineList = timeline.getByRole('list', { name: '运行事件', exact: true })
  await expect(timelineList.getByText('9007199254740994', { exact: true })).toBeVisible()
  await expect(timelineList.getByText('EFFECT_REVIEW_REQUIRED', { exact: true })).toBeVisible()
  await fit(timelineList)
  await timelineList.screenshot({
    path: testInfo.outputPath('mobile-events.png'),
    animations: 'disabled',
  })
  await page.goBack()
  await page.getByRole('tab', { name: 'Outbox', exact: true }).click()
  const outbox = page.getByRole('list', { name: 'Outbox', exact: true })
  const second = outbox.getByRole('listitem').filter({ hasText: events[1]!.eventId })
  await expect(outbox.getByRole('listitem')).toHaveCount(2)
  await expect(second.getByText(events[1]!.revision, { exact: true })).toBeVisible()
  await fit(outbox)
  await outbox.screenshot({
    path: testInfo.outputPath('mobile-outbox.png'),
    animations: 'disabled',
  })
  await second.getByRole('button', { name: '核实并处置', exact: true }).click()
  const dialog = page.getByRole('dialog', { name: '核实并处置', exact: true })
  await expect(dialog.getByText(events[1]!.eventId, { exact: true })).toBeVisible()
  await expect(dialog.getByText(events[1]!.revision, { exact: true })).toBeVisible()
  await expect(dialog.getByText(events[0]!.eventId, { exact: true })).toHaveCount(0)
  await expect(dialog.getByRole('radio', { name: '放弃投递', exact: true })).toHaveCount(0)
  await dialog.getByRole('button', { name: /取\s*消|Cancel/ }).click()
  await expect(dialog).toBeHidden()

  await page.setViewportSize({ width: 1440, height: 900 })
  await expect(outbox).toHaveCount(0)
  const desktopRow = page.getByRole('row').filter({ hasText: events[1]!.eventId })
  await expect(desktopRow).toBeVisible()
  await desktopRow.getByRole('button', { name: '核实并处置', exact: true }).click()
  await expect(dialog.getByText(events[1]!.eventId, { exact: true })).toBeVisible()
  await expect(dialog.getByText(events[1]!.revision, { exact: true })).toBeVisible()
  await dialog.getByRole('button', { name: /取\s*消|Cancel/ }).click()
  await expect(dialog).toBeHidden()
})
