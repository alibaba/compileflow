import { expect, test } from '@playwright/test'

for (const [model, id, name] of [
  ['TBBPM', 'join', 'Join'],
  ['BPMN', 'decision', 'Amount decision'],
] as const) {
  test(`the ${model} showcase opens the selected node in its new local copy only`, async ({
    page,
  }) => {
    await page.setViewportSize({ width: 1440, height: 900 })
    await page.goto('/')
    const showcase = page.getByTestId('home-showcase')
    if (model === 'BPMN') await showcase.getByRole('button', { name: model }).click()
    await expect(showcase.getByRole('link', { name: '编辑示例' })).toBeVisible()
    const target = showcase.locator(`[data-element-id="${id}"]`)
    await target.press('Enter')
    await expect(target).toHaveAttribute('aria-pressed', 'true')
    const link = showcase.getByRole('link', { name: '编辑此节点' })
    await expect(link).toBeVisible()
    await link.click()
    await page.waitForURL((url) => url.searchParams.get('source') === 'workspaceProcess')
    const copy = new URL(page.url())
    expect(copy.searchParams.get('processId')).toBeTruthy()
    expect(copy.searchParams.has('nodeId')).toBe(false)
    const selected = page.locator('.x6-node-selected')
    const field = page.getByRole('textbox', { name: '节点名称', exact: true })
    await expect(selected).toHaveAttribute('data-cell-id', id)
    await expect(selected).toBeInViewport()
    await expect(field).toHaveValue(name)
    await page.locator('.x6-node[data-cell-id="start"]').click()
    await expect(selected).toHaveAttribute('data-cell-id', 'start')
    await expect(field).toHaveValue('Start')

    await page.reload()
    await expect(page.locator(`.x6-node[data-cell-id="${id}"]`)).toBeVisible()
    await expect(selected).toHaveCount(0)
    await expect(field).toBeHidden()
  })
}

test('a second copy cannot redirect a node selection to an older draft', async ({ page }) => {
  await page.goto('/')
  const showcase = page.getByTestId('home-showcase')
  await showcase.getByRole('link', { name: '编辑示例' }).click()
  await page.waitForURL((url) => url.searchParams.get('source') === 'workspaceProcess')
  const original = page.url()
  const join = page.locator('.x6-node[data-cell-id="join"]')
  await expect(join).toBeVisible()
  await expect(page.locator('.x6-node-selected')).toHaveCount(0)
  await page.goBack()
  await showcase.locator('[data-element-id="join"]').click()
  await showcase.getByRole('link', { name: '编辑此节点' }).click()
  await expect(join).toHaveClass(/x6-node-selected/)
  expect(new URL(page.url()).searchParams.get('processId')).not.toBe(
    new URL(original).searchParams.get('processId')
  )
  await page.goto(original)
  await expect(join).toBeVisible()
  await expect(page.locator('.x6-node-selected')).toHaveCount(0)
})
