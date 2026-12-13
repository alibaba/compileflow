import { expect, test, type Locator } from '@playwright/test'

test.setTimeout(120_000)
test.use({ viewport: { width: 1440, height: 1000 } })

async function expectNames(fields: Locator, expected: string[]) {
  await expect
    .poll(() =>
      fields.evaluateAll((inputs) => inputs.map((input) => (input as HTMLInputElement).value))
    )
    .toEqual(expected)
}

test('keyboard parameter moves continue with the same input and reverse at the boundaries', async ({
  page,
}) => {
  await page.goto('/build/designer?modelType=tbbpm&source=new')
  await expect(page.locator('.x6-graph')).toBeVisible({ timeout: 60_000 })
  const task = page.locator('.drag-palette-item').filter({ hasText: '自动任务' }).first()
  await task.focus()
  await page.keyboard.press('Enter')

  const panel = page.locator('.tbbpm-designer-right-sider')
  await expect(panel.locator('.ant-tabs-tab').nth(1)).toBeVisible({ timeout: 60_000 })
  await panel.locator('.ant-tabs-tab').nth(1).click()
  for (const name of ['A', 'B', 'C']) {
    await panel.getByRole('button', { name: /添\s*加/ }).click()
    await panel
      .locator('.action-mapping-card')
      .last()
      .getByRole('textbox', { name: '方法形参名', exact: true })
      .fill(name)
  }

  const cards = panel.locator('.action-mapping-card')
  const names = panel.getByRole('textbox', { name: '方法形参名', exact: true })
  const down = (index: number) =>
    cards.nth(index).getByRole('button', { name: '延后对此输入求值', exact: true })
  const up = (index: number) =>
    cards.nth(index).getByRole('button', { name: '提前对此输入求值', exact: true })
  await down(0).focus()

  await page.keyboard.press('Enter')
  await expectNames(names, ['B', 'A', 'C'])
  await expect(down(1)).toBeFocused()

  await page.keyboard.press('Enter')
  await expectNames(names, ['B', 'C', 'A'])
  await expect(down(2)).toBeDisabled()
  await expect(up(2)).toBeFocused()

  await page.keyboard.press('Enter')
  await expectNames(names, ['B', 'A', 'C'])
  await expect(up(1)).toBeFocused()

  await page.keyboard.press('Enter')
  await expectNames(names, ['A', 'B', 'C'])
  await expect(up(0)).toBeDisabled()
  await expect(down(0)).toBeFocused()
})
