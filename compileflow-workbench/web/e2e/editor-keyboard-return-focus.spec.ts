import { expect, test, type Locator, type Page } from '@playwright/test'

import { assertNoPageErrors } from './journey-helpers'

const TIMEOUT = 20_000

test.use({ locale: 'en-US', storageState: { cookies: [], origins: [] } })
test.setTimeout(90_000)

async function expectReachableFocus(target: Locator, inDocumentStrip = false) {
  await expect(target).toBeFocused()
  await expect
    .poll(() =>
      target.evaluate((element, useStrip) => {
        const box = element.getBoundingClientRect()
        const strip = useStrip
          ? element.closest('.document-session-strip')?.getBoundingClientRect()
          : null
        const left = Math.max(0, strip?.left ?? 0)
        const right = Math.min(innerWidth, strip?.right ?? innerWidth)
        const x = box.x + box.width / 2
        const y = box.y + box.height / 2
        const hit = document.elementFromPoint(x, y)
        return (
          box.left >= left - 1 &&
          box.right <= right + 1 &&
          box.top >= 0 &&
          box.bottom <= innerHeight &&
          (hit === element || (hit !== null && element.contains(hit)))
        )
      }, inDocumentStrip)
    )
    .toBe(true)
}

async function renameAndSave(page: Page, name: string) {
  await page.getByRole('button', { name: 'Rename flow', exact: true }).click()
  const input = page.locator('.flow-name-editor input')
  await input.fill(name)
  await input.press('Enter')
  await expect(page.locator('.flow-name-text')).toHaveText(name)
  await page.keyboard.press('ControlOrMeta+s')
  await expect(page.getByRole('button', { name: 'Saved', exact: true })).toBeVisible({
    timeout: TIMEOUT,
  })
}

async function openConnection(page: Page) {
  const trigger = page.getByRole('button', {
    name: 'Connect nodes (keyboard accessible)',
    exact: true,
  })
  await trigger.focus()
  await page.keyboard.press('Enter')
  const dialog = page.getByRole('dialog', { name: 'Create connection', exact: true })
  await expect(dialog).toBeVisible()
  await expect(dialog).not.toHaveClass(/ant-zoom-appear/)
  return { trigger, dialog }
}

async function selectConnection(page: Page, dialog: Locator, source: string, target: string) {
  const options = page.locator(
    '.ant-select-dropdown:visible .ant-select-item-option:not(.ant-select-item-option-disabled)'
  )
  const sourceInput = dialog.getByRole('combobox').nth(0)
  await sourceInput.fill(source)
  const sourceOption = options.filter({ hasText: source }).first()
  await expect(sourceOption).toBeVisible()
  await expect(sourceOption).not.toHaveAttribute('aria-disabled', 'true')
  await sourceInput.press('ArrowDown')
  await expect(sourceOption).toHaveClass(/ant-select-item-option-active/)
  await sourceInput.press('Enter')
  await expect(dialog.locator('.ant-select').nth(0)).toContainText(source)
  const targetInput = dialog.getByRole('combobox').nth(1)
  await targetInput.fill(target)
  const targetOption = options.filter({ hasText: target }).first()
  await expect(targetOption).toBeVisible()
  await expect(targetOption).not.toHaveAttribute('aria-disabled', 'true')
  await targetInput.press('ArrowDown')
  await expect(targetOption).toHaveClass(/ant-select-item-option-active/)
  await targetInput.press('Enter')
  await expect(dialog.locator('.ant-select').nth(1)).toContainText(target)
}

for (const width of [1440, 390]) {
  for (const theme of ['light', 'dark'] as const) {
    test.describe(`${width}px ${theme} keyboard return focus`, () => {
      test.use({ viewport: { width, height: width === 390 ? 844 : 1000 } })
      let writes: string[]
      let pageErrors: Error[]

      test.beforeEach(async ({ page }) => {
        writes = []
        pageErrors = []
        page.on('pageerror', (error) => pageErrors.push(error))
        await page.addInitScript((value) => {
          localStorage.setItem('compileflow:theme', value)
        }, theme)
        await page.route(
          (url) => url.pathname.startsWith('/api/'),
          async (route) => {
            if (route.request().method() !== 'GET') {
              writes.push(`${route.request().method()} ${route.request().url()}`)
            }
            await route.fulfill({ status: 503, contentType: 'application/json', body: '{}' })
          }
        )
      })

      test.afterEach(async ({ page }, testInfo) => {
        await testInfo.attach('page-errors.json', {
          body: JSON.stringify(
            { url: page.url(), errors: pageErrors.map((error) => error.message) },
            null,
            2
          ),
          contentType: 'application/json',
        })
        expect(writes).toEqual([])
        await assertNoPageErrors(pageErrors)
      })

      test('closing long document tabs keeps the next, previous and workspace targets reachable', async ({
        page,
      }, testInfo) => {
        await page.goto('/build/designer?modelType=tbbpm&source=new')
        await expect(page.locator('.x6-graph')).toBeVisible({ timeout: TIMEOUT })
        const names = Array.from(
          { length: 8 },
          (_, index) => `Document ${index + 1} - customer eligibility and regional campaign rules`
        )
        for (const [index, name] of names.entries()) {
          if (index > 0) {
            await page.getByRole('button', { name: 'Back to Build', exact: true }).click()
            await page.getByRole('button', { name: /New BPMN/ }).click()
            await expect(page.locator('.x6-graph')).toBeVisible({ timeout: TIMEOUT })
          }
          await renameAndSave(page, name)
        }
        await expect(page.locator('.document-session-close')).toHaveCount(7)
        const open = (name: string) =>
          page.locator('.document-session-open').filter({ hasText: name })
        const close = (name: string) =>
          page.getByRole('button', { name: `Close ${name}`, exact: true })

        await page.mouse.move(width / 2, width === 390 ? 600 : 700)
        await expect(page.getByRole('tooltip')).toHaveCount(0)
        await close(names[3]!).focus()
        await page.keyboard.press('Enter')
        await expect(close(names[3]!)).toHaveCount(0)
        await expectReachableFocus(open(names[4]!), true)
        if (testInfo.project.name === 'chromium') {
          const screenshot = testInfo.outputPath(`document-${width}-${theme}.png`)
          await page.screenshot({ path: screenshot })
          await testInfo.attach('document-focus', { path: screenshot, contentType: 'image/png' })
        }

        await close(names[6]!).focus()
        await page.keyboard.press('Enter')
        await expect(close(names[6]!)).toHaveCount(0)
        await expectReachableFocus(open(names[5]!), true)

        while ((await page.locator('.document-session-close').count()) > 0) {
          const count = await page.locator('.document-session-close').count()
          await page.locator('.document-session-close').first().focus()
          await page.keyboard.press('Enter')
          await expect(page.locator('.document-session-close')).toHaveCount(count - 1)
        }
        await expectReachableFocus(
          page.getByRole('button', { name: 'Open workspace', exact: true })
        )
        await expect(page.locator('.flow-name-text')).toHaveText(names[7]!)
      })

      for (const modelType of ['tbbpm', 'bpmn'] as const) {
        test(`${modelType} connection dialog restores its trigger and resets only after closing`, async ({
          page,
        }) => {
          const template = modelType === 'tbbpm' ? 'tpl-4' : 'tpl-1'
          await page.goto(
            `/build/designer?modelType=${modelType}&source=template&templateId=${template}`
          )
          await expect(page.locator('.x6-node')).toHaveCount(2, { timeout: TIMEOUT })
          const initialEdges = await page.locator('.x6-edge').count()
          if (width === 390) {
            await page.getByRole('button', { name: 'Expand node palette', exact: true }).click()
          }
          const label = modelType === 'tbbpm' ? 'Auto task' : 'Service task'
          await page.locator('.drag-palette-item').filter({ hasText: label }).first().click()
          await expect(page.locator('.x6-node')).toHaveCount(3)
          const target = page.locator('.x6-node').last()
          const targetId = (await target.getAttribute('data-cell-id'))!
          const selected = page.locator('.x6-node-selected')
          await expect(selected).toHaveAttribute('data-cell-id', targetId)

          let { trigger, dialog } = await openConnection(page)
          await expect(dialog.locator('.ant-select').nth(0)).toContainText(targetId)
          await page.keyboard.press('Escape')
          await expect(dialog).toBeHidden()
          await expectReachableFocus(trigger)
          await expect(selected).toHaveAttribute('data-cell-id', targetId)
          await expect(page.locator('.x6-edge')).toHaveCount(initialEdges)

          ;({ trigger, dialog } = await openConnection(page))
          await selectConnection(page, dialog, 'Start', targetId)
          await dialog.getByRole('button', { name: 'Cancel', exact: true }).click()
          await expect(dialog).toBeHidden()
          await expectReachableFocus(trigger)
          await expect(selected).toHaveAttribute('data-cell-id', targetId)

          ;({ trigger, dialog } = await openConnection(page))
          await expect(dialog.locator('.ant-select').nth(1)).toContainText(
            'Search and choose a target node'
          )
          await expect(dialog.locator('.ant-select').nth(0)).toContainText(targetId)
          await selectConnection(page, dialog, 'Start', targetId)
          await dialog.getByRole('button', { name: 'Create', exact: true }).click()
          await expect(dialog).toBeHidden()
          await expectReachableFocus(trigger)
          await expect(page.locator('.x6-edge')).toHaveCount(initialEdges + 1)
          await expect(selected).toHaveCount(0)
          await expect(page.locator('.edge-info-block')).toContainText(targetId)

          await page.keyboard.press('ControlOrMeta+z')
          await expect(page.locator('.x6-edge')).toHaveCount(initialEdges)
        })
      }
    })
  }
}
