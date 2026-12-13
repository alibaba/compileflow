import { expect, test, type Page } from '@playwright/test'

const node = (page: Page, id: string) => page.locator('.x6-node[data-cell-id="' + id + '"]')

async function open(page: Page, example = 'tbbpm.parallel') {
  await page.addInitScript(() => localStorage.setItem('compileflow:language', 'zh'))
  await page.goto(
    '/build/designer?source=example&modelType=' +
      example.split('.')[0] +
      '&exampleId=learn.' +
      example
  )
  return page.locator('#studio-dock-right')
}

test.use({ viewport: { width: 1440, height: 930 } })

test('compares the first same-type candidate without editing or changing the selection', async ({
  page,
}) => {
  const panel = await open(page)
  await node(page, 'left').click()
  await panel.getByRole('button', { name: '对比节点配置' }).click()
  const dialog = page.getByRole('dialog')
  const rows = dialog.locator('.node-differences')
  await expect(rows.locator('pre')).toHaveText(['20', '22', 'leftResult', 'rightResult'])
  await dialog.getByText(/全部属性/).click()
  await expect(rows).toContainText('qlexpress')
  await expect(rows.locator('[data-different="true"]')).toHaveCount(2)
  const selectPeer = dialog.getByRole('combobox', { name: '选择对比节点' })
  await selectPeer.click()
  await expect(selectPeer).toHaveAttribute('aria-expanded', 'true')
  await page.keyboard.press('Escape')
  await expect(selectPeer).toHaveAttribute('aria-expanded', 'false')
  await expect(dialog).toBeVisible()
  await selectPeer.fill('fork')
  await page.locator('.ant-select-item-option').filter({ hasText: 'Fork' }).click()
  await expect(rows).toContainText('parallel')
  await expect(selectPeer).toHaveAttribute('aria-expanded', 'false')
  await page.keyboard.press('Escape')
  await expect(dialog).toBeHidden()
  await expect(panel.getByRole('button', { name: '对比节点配置' })).toBeFocused()
  await expect(panel.getByRole('textbox', { name: '节点名称' })).toHaveValue('Left calculation')
  await expect(page.getByRole('button', { name: /^撤销/ })).toBeDisabled()
})

test('moves between the graph, branches and a selected property with keyboard focus intact', async ({
  page,
}) => {
  const panel = await open(page)
  await node(page, 'fork').click()
  const links = panel.locator('.studio-links li')
  await expect(links).toHaveCount(3)
  const right = links.filter({ hasText: 'Right calculation' })
  await right.hover()
  await expect(page.locator('.x6-edge[data-inspected]')).toHaveCount(1)
  await right.getByRole('button', { name: '转到 Right calculation' }).click()
  await expect(page.locator('.x6-edge[data-inspected]')).toHaveCount(0)
  // Check the exact graph ID without writing to the host clipboard.
  await page.evaluate(() => {
    Object.defineProperty(navigator, 'clipboard', {
      value: { writeText: async (value: string) => sessionStorage.setItem('copiedId', value) },
    })
  })
  await panel.getByRole('button', { name: '复制节点 ID' }).click()
  expect(await page.evaluate(() => sessionStorage.getItem('copiedId'))).toBe('right')
  const find = panel.getByRole('button', { name: '查找属性' })
  const search = panel.getByRole('combobox', { name: '查找当前节点的属性' })
  await find.click()
  await search.press('Escape')
  await expect(find).toBeFocused()
  await find.click()
  await search.fill('执行语义')
  await expect(page.locator('.ant-select-item-option:visible')).toHaveText(['执行语义'])
  await search.press('Enter')
  await expect(panel.getByRole('combobox', { name: '执行语义', exact: true })).toBeFocused()
  await expect
    .poll(() => panel.locator('.right-panel-content').evaluate((el) => el.scrollTop))
    .toBeGreaterThan(0)
  await panel.getByRole('tab', { name: '流向' }).click()
  await panel.getByRole('button', { name: '转到 Fork' }).click()
  await expect(links).toHaveCount(3)
  await expect
    .poll(() => panel.locator('.right-panel-content').evaluate((el) => el.scrollTop))
    .toBe(0)
})

test('keeps BPMN conditions distinct when both branches go to the same end event', async ({
  page,
}) => {
  const panel = await open(page, 'bpmn.branch-selection')
  await node(page, 'decision').click()
  const links = panel.locator('.studio-links li')
  await expect(links.filter({ hasText: 'amount < 100' })).toHaveCount(1)
  await links
    .filter({ hasText: 'amount >= 100' })
    .getByRole('button', { name: /编辑连线/ })
    .click()
  await expect(panel.getByRole('textbox', { name: '条件表达式' })).toHaveValue('amount >= 100')
  await expect(page.getByRole('button', { name: /^撤销/ })).toBeDisabled()
})

test('shows both comparison columns on a compact phone', async ({ page }) => {
  await page.setViewportSize({ width: 320, height: 760 })
  const panel = await open(page)
  await node(page, 'left').click()
  await page.getByRole('button', { name: '展开属性面板' }).click()
  await panel.getByRole('button', { name: '对比节点配置' }).click()
  const dialog = page.getByRole('dialog')
  await expect(dialog.getByText('rightResult')).toBeInViewport()
  for (const el of [dialog, dialog.locator('.node-differences')]) {
    await expect
      .poll(() => el.evaluate((element) => element.scrollWidth - element.clientWidth))
      .toBeLessThanOrEqual(1)
  }
})
