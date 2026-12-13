import { expect, test } from '@playwright/test'

const drafts = [
  {
    id: 'search-layout-readable',
    code: 'audit.marketing.checkout.customer.segmentation.discount.dispatch.workflow.long.identifier.for.mobile.search',
    name: 'SearchAudit — Customer segmentation and discount dispatch with a deliberately long descriptive workflow name',
  },
  {
    id: 'search-layout-unbroken',
    code: 'a'.repeat(200),
    name: 'SearchAudit' + 'LongUnbrokenName'.repeat(12),
  },
]

for (const width of [320, 390, 768]) {
  test(`search keeps long draft identities readable and opens the exact draft at ${width}px`, async ({
    context,
    page,
  }, testInfo) => {
    await page.setViewportSize({ width, height: 844 })
    await page.addInitScript(() => localStorage.setItem('compileflow:language', 'en'))
    const backendWrites: string[] = []
    await context.route('**/api/**', async (route) => {
      if (!['GET', 'HEAD', 'OPTIONS'].includes(route.request().method())) {
        backendWrites.push(route.request().method() + ' ' + route.request().url())
        await route.abort()
        return
      }
      await route.continue()
    })
    await page.goto('/')
    await page.evaluate(async (drafts) => {
      const storageModule = '/src/authoring/designer/api/processStorage.ts'
      const { processStorage } = await import(storageModule)
      for (const draft of drafts) {
        await processStorage.createProcess({
          ...draft,
          type: 'TBBPM',
          definition: `<bpm code="${draft.code}" name="${draft.name}">
            <start id="start" g="80,100,80,80"><transition to="end"/></start>
            <end id="end" g="400,100,80,80"/>
          </bpm>`,
          createdAt: Date.now(),
          updatedAt: Date.now(),
        })
      }
    }, drafts)

    for (const draft of drafts) {
      if (width <= 767) {
        await page.getByRole('button', { name: 'Open menu', exact: true }).click()
        await page.getByRole('button', { name: 'Global search', exact: true }).click()
      } else {
        await page.getByRole('button', { name: 'Open global search (Ctrl+K or ⌘K)' }).click()
      }
      await page
        .getByRole('textbox', { name: 'Search examples and local processes' })
        .fill('SearchAudit')
      const dialog = page.getByRole('dialog', { name: 'Global search', exact: true })
      const row = dialog.getByRole('button', { name: new RegExp(draft.name) })
      await expect(row).toBeVisible()
      await expect
        .poll(() =>
          dialog.evaluate((element) =>
            Math.abs(element.getBoundingClientRect().width - element.clientWidth)
          )
        )
        .toBeLessThan(1)
      await expect(row).toHaveAccessibleName(new RegExp(draft.name))
      await expect(row.getByTitle(draft.code, { exact: true })).toHaveText(draft.code)
      const dimensions = await row.evaluate((element) => {
        const rect = element.getBoundingClientRect()
        return {
          height: rect.height,
          left: rect.left,
          right: rect.right,
          scrollWidth: element.scrollWidth,
          clientWidth: element.clientWidth,
        }
      })
      expect(dimensions.height).toBeLessThanOrEqual(88)
      expect(dimensions.left).toBeGreaterThanOrEqual(0)
      expect(dimensions.right).toBeLessThanOrEqual(width)
      expect(dimensions.scrollWidth).toBeLessThanOrEqual(dimensions.clientWidth + 1)
      await testInfo.attach(`${draft.id}-${width}.json`, {
        body: JSON.stringify({ width, draftId: draft.id, ...dimensions }),
        contentType: 'application/json',
      })
      await page.screenshot({
        path: testInfo.outputPath(`${draft.id}-${width}.png`),
        fullPage: true,
      })

      await row.click()
      await expect(page).toHaveURL(
        (url) =>
          url.pathname === '/build/designer' &&
          url.searchParams.get('processId') === draft.id &&
          url.searchParams.get('source') === 'workspaceProcess'
      )
      await expect(page.locator('.x6-graph')).toBeVisible()
      await page.goto('/')
    }
    expect(backendWrites).toEqual([])
  })
}
