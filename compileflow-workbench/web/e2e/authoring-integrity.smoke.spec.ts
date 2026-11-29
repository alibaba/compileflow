import { expect, test } from '@playwright/test'

test('global search has one owner before and after opening the mobile drawer and resizing', async ({
  page,
}) => {
  await page.setViewportSize({ width: 390, height: 844 })
  await page.goto('/build')
  await page.keyboard.press('Control+k')
  await expect(page.getByRole('dialog', { name: '全局搜索' })).toHaveCount(1)
  await page.keyboard.press('Escape')
  await page.getByRole('button', { name: '打开导航菜单' }).click()
  await expect(page.getByRole('dialog')).toBeVisible()
  await page.setViewportSize({ width: 1280, height: 900 })
  await expect(page.getByRole('dialog')).toHaveCount(0)
  await page.keyboard.press('Control+k')
  await expect(page.getByRole('dialog', { name: '全局搜索' })).toHaveCount(1)
  await page.keyboard.press('Escape')
  await expect(page.getByRole('dialog')).toHaveCount(0)
})

test('compact BPMN toolbar opens process variables', async ({ page }) => {
  await page.setViewportSize({ width: 700, height: 900 })
  await page.goto('/build/designer?modelType=bpmn')
  await expect(page.locator('.x6-graph')).toBeVisible()
  await page.locator('.header-more-btn').click()
  await page.getByRole('menuitem', { name: /工具/ }).hover()
  await page.getByRole('menuitem', { name: /变量管理/ }).click()
  await expect(page.getByRole('dialog', { name: /流程变量/ })).toBeVisible()
})

test('an unfinished named Wait survives save and reload with validation errors', async ({
  page,
}) => {
  await page.goto('/build/designer?modelType=tbbpm')
  await expect(page.locator('.x6-graph')).toBeVisible()
  await expect(page.locator('.x6-node')).toHaveCount(0)
  const palette = page.locator('.drag-palette-item').filter({ hasText: '等待任务' }).first()
  await palette.focus()
  await page.keyboard.press('Enter')
  await expect(page.locator('.x6-node')).toHaveCount(1)
  await page.locator('.x6-node').click()
  await page.getByRole('tab', { name: '等待属性', exact: true }).click()
  await expect(page.getByRole('textbox', { name: '事件名称', exact: true })).toHaveCount(0)
  await page.getByRole('switch', { name: '限定事件名称', exact: true }).click()
  await expect(page.getByRole('textbox', { name: '事件名称', exact: true })).toHaveValue('')
  await expect(page.locator('.modified-indicator')).toHaveCount(1)
  await page.getByRole('button', { name: '适应画布', exact: true }).focus()
  await page.keyboard.press('Control+s')
  await expect(page.locator('.modified-indicator')).toHaveCount(0)
  await expect(page.getByRole('button', { name: '已保存', exact: true })).toBeVisible()

  await page.reload()
  await expect(page.locator('.x6-graph')).toBeVisible()
  const waitNode = page.locator('.x6-node')
  await expect(waitNode).toHaveCount(1)
  await waitNode.click()
  await page.getByRole('tab', { name: '等待属性', exact: true }).click()
  await expect(page.getByRole('textbox', { name: '事件名称', exact: true })).toHaveValue('')

  await page.getByRole('button', { name: '验证流程', exact: true }).click()
  const issue = page
    .locator('.validation-result-panel .validation-issue-item')
    .filter({ hasText: '请输入非空白事件名称' })
  await expect(issue).toBeVisible()
  await expect(issue.locator('.anticon-close-circle')).toBeVisible()
})
