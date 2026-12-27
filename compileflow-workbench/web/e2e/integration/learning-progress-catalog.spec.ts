import { expect, test, type BrowserContext } from '@playwright/test'

import type { Example } from '../../src/shared/contracts'

const example: Example = {
  id: 'current-catalog-example',
  name: 'Current catalog example',
  description: 'A current example with no completed history.',
  category: 'basics',
  duration: '5 minutes',
  difficulty: 1,
  level: 0,
  tags: [],
  modelType: 'TBBPM',
  code: '<bpm code="catalog.current"><start id="start"><transition to="end"/></start><end id="end"/></bpm>',
  overview: '# Current example',
  documentation: '# Instructions',
  explanation: '',
  nextSteps: '',
  keyConcepts: [],
  whatYouWillLearn: ['Read the current example.'],
}

async function installCatalog(context: BrowserContext, catalog: Promise<Example[] | null>) {
  await context.addInitScript(() => {
    localStorage.setItem('compileflow:language', 'en')
    for (const id of ['removed-one', 'removed-two']) {
      localStorage.setItem(`compileflow:learning-progress:completed:${id}`, '1')
    }
  })
  await context.route('**/api/examples**', async (route) => {
    const pathname = new URL(route.request().url()).pathname
    if (pathname === '/api/examples') {
      const entries = await catalog
      await route.fulfill(
        entries === null
          ? { status: 503, json: { message: 'Catalog temporarily unavailable' } }
          : { json: entries }
      )
    } else if (pathname === `/api/examples/${example.id}`) {
      await route.fulfill({ json: example })
    } else {
      await route.abort()
    }
  })
  await context.route('**/api/execution-capabilities', (route) =>
    route.fulfill({
      json: {
        target: 'PROCESS',
        environment: 'PREVIEW',
        admissionEnabled: false,
        previewEnabled: false,
        resultsEnabled: false,
        operatorEnabled: false,
        routeCompletion: 'AUTHORITY_VISIBLE',
      },
    })
  )
}

for (const width of [390, 1440]) {
  test(`learning progress counts only the current catalog at ${width}px`, async ({
    context,
    page,
  }, testInfo) => {
    await page.setViewportSize({ width, height: 900 })
    await installCatalog(context, Promise.resolve([example]))
    await page.goto(`/learn/examples/${example.id}`)
    const progress = page.locator('section').filter({
      has: page.getByRole('heading', { name: 'Progress', exact: true }),
    })
    await expect(progress).toContainText('0 / 1')
    await expect(
      progress.getByRole('button', { name: 'Mark as complete', exact: true })
    ).toBeEnabled()
    await progress.getByRole('button', { name: 'Mark as complete', exact: true }).click()
    await expect(progress).toContainText('1 / 1')
    await expect(
      progress.getByRole('button', { name: 'Mark as complete', exact: true })
    ).toHaveCount(0)
    expect(
      await page.evaluate(() =>
        localStorage.getItem('compileflow:learning-progress:completed:removed-one')
      )
    ).toBe('1')
    await progress.scrollIntoViewIfNeeded()
    await page.screenshot({ path: testInfo.outputPath(`catalog-progress-${width}.png`) })
  })

  test(`learning progress does not invent totals while the catalog is unavailable at ${width}px`, async ({
    context,
    page,
  }) => {
    await page.setViewportSize({ width, height: 900 })
    let finish!: (entries: Example[] | null) => void
    const catalog = new Promise<Example[] | null>((resolve) => {
      finish = resolve
    })
    await installCatalog(context, catalog)
    await page.goto(`/learn/examples/${example.id}`)
    const progress = page.locator('section').filter({
      has: page.getByRole('heading', { name: 'Progress', exact: true }),
    })
    try {
      await expect(progress).toContainText('Overall progress')
      await expect(progress).toContainText('—')
      await expect(progress.locator('.ant-progress')).toHaveCount(0)
    } finally {
      const unavailable = page.waitForResponse(
        (response) =>
          new URL(response.url()).pathname === '/api/examples' && response.status() === 503
      )
      finish(null)
      await unavailable
    }
    await expect(progress).toContainText('—')
    await expect(progress.locator('.ant-progress')).toHaveCount(0)
    await progress.getByRole('button', { name: 'Mark as complete', exact: true }).click()
    await expect(
      progress.getByRole('button', { name: 'Mark as complete', exact: true })
    ).toHaveCount(0)
    await expect(progress.locator('.ant-progress')).toHaveCount(0)
  })
}
