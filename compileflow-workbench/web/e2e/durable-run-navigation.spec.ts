import { expect, test, type Page } from '@playwright/test'

import type { components } from '../src/shared/contracts/generated/workbenchServerOpenApi'

async function serveDurableRuns(page: Page) {
  let admittedId = ''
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
  const create = page.getByRole('button', { name: '创建 Run', exact: true })
  await create.scrollIntoViewIfNeeded()
  expect(await page.evaluate(() => window.scrollY)).toBeGreaterThan(200)
  await create.click()
  await expect(page.getByRole('cell', { name: 'RUN_CREATED', exact: true })).toBeVisible()
  const heading = page.getByRole('heading', { name: 'Durable Runs', exact: true })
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
