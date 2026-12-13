import { expect, test, type Page } from '@playwright/test'

import { replaceMonacoText } from './monaco-test-helpers'

const parallel = '/build/designer?modelType=tbbpm&exampleId=learn.tbbpm.parallel&source=example'
const button = (page: Page, name: string) => page.getByRole('button', { name, exact: true })
const selected = (page: Page, id: string) =>
  expect(page.locator('.x6-node-selected')).toHaveAttribute('data-cell-id', id)

test.use({ viewport: { width: 1440, height: 960 } })

test('branch navigation and XML declarations share a selection until the XML draft changes', async ({
  page,
}) => {
  await page.goto(parallel)
  await page.locator('.x6-node[data-cell-id="fork"]').click()
  await expect(page.locator('.x6-edge[data-trail=in]')).toHaveCount(1)
  await expect(page.locator('.x6-edge[data-trail=out]')).toHaveCount(2)
  await button(page, '下游 2').click()
  await page.getByRole('menuitem', { name: /Right calculation/ }).click()
  await selected(page, 'right')
  await expect(page.locator('.x6-edge[data-trail=out]')).toHaveCount(1)
  await button(page, '在分栏中查看 XML').click()
  const nav = page.locator('.studio-source-nav')
  await expect(nav).toContainText('L19')
  await expect(page.locator('.studio-source-line')).toBeVisible()
  await expect
    .poll(async () => (await page.locator('.x6-graph-scroller').boundingBox())?.width)
    .toBeGreaterThan(730)
  await page.locator('.studio-source-pin').nth(1).click()
  await selected(page, 'fork')
  await expect(nav).toContainText('L8')
  await page.getByTestId('designer-tab-xml').click()
  const input = nav.locator('input')
  await input.fill('join')
  await page.locator('.ant-select-item-option').filter({ hasText: 'Join' }).click()
  await selected(page, 'join')
  await expect(page.getByRole('tab', { name: '分栏' })).toHaveAttribute('aria-selected', 'true')
  await expect(nav).toContainText('L26')
  await expect(button(page, '放弃修改')).toBeDisabled()
  await replaceMonacoText(page.locator('.xml-code-editor-body .monaco-editor'), '<bpm />')
  await expect(nav).toHaveCount(0)
  await expect(page.locator('.studio-source-pin')).toHaveCount(0)
  await button(page, '放弃修改').click()
  await expect(nav).toContainText('L26')
})

test('BPMN connections to the same destination keep both conditions', async ({ page }) => {
  await page.goto(
    '/build/designer?modelType=bpmn&exampleId=learn.bpmn.branch-selection&source=example'
  )
  await page.locator('.x6-node[data-cell-id="decision"]').click()
  await button(page, '下游 2').click()
  await expect(page.getByRole('menuitem', { name: /amount >= 100/ })).toBeVisible()
  await page.getByRole('menuitem', { name: /amount < 100/ }).click()
  await selected(page, 'end')
  await button(page, '在分栏中查看 XML').click()
  await expect(page.locator('.studio-source-line')).toBeVisible()
  await expect(page.locator('.studio-source-nav')).toContainText('end')
})

for (const type of ['bpmn', 'tbbpm']) {
  test(type + ' connected endpoints and task insertion each undo in one step', async ({ page }) => {
    await page.goto('/build/designer?source=new&modelType=' + type)
    const start = page.getByRole('button', { name: /添加并连接起止节点/ })
    await start.click()
    const nodes = page.locator('.x6-node')
    const edges = page.locator('.x6-edge')
    await expect(nodes).toHaveCount(2)
    await expect(edges).toHaveCount(1)
    await page.locator('.studio-trail').getByRole('button', { name: '插入任务' }).click()
    await page.getByRole('menuitem', { name: /脚本任务/ }).click()
    await expect(nodes).toHaveCount(3)
    await expect(edges).toHaveCount(2)
    await expect(page.locator('.x6-edge[data-trail=in]')).toHaveCount(1)
    await expect(page.locator('.x6-edge[data-trail=out]')).toHaveCount(1)
    const undo = page.getByRole('button', { name: /^撤销/ })
    await undo.click()
    await expect(nodes).toHaveCount(2)
    await expect(edges).toHaveCount(1)
    await undo.click()
    await expect(nodes).toHaveCount(0)
    await expect(start).toBeVisible()
    await page.getByRole('button', { name: /^重做/ }).click()
    await expect(nodes).toHaveCount(2)
    await expect(edges).toHaveCount(1)
  })
}

test('overview pans by mouse and keyboard without editing the flow', async ({ page }) => {
  await page.goto(parallel)
  const fork = page.locator('.x6-node[data-cell-id="fork"]')
  await expect(fork).toBeVisible()
  await button(page, '导航图').click()
  const map = page.locator('.studio-map')
  await expect(map.locator('rect')).toHaveCount(7)
  const x = async () => (await fork.boundingBox())!.x
  const orig = await x()
  await map.press('ArrowRight')
  await expect.poll(x).toBeLessThan(orig - 20)
  await map.press('Enter')
  await expect.poll(x).toBeGreaterThan(orig - 5)
  const box = (await map.boundingBox())!
  await page.mouse.move(box.x + box.width / 2, box.y + box.height / 2)
  await page.mouse.down()
  await page.mouse.move(box.x + box.width / 4, box.y + box.height / 2, { steps: 5 })
  await page.mouse.up()
  await expect.poll(x).toBeGreaterThan(orig + 30)
  await expect(button(page, '重置缩放')).toContainText('100%')
  await expect(page.getByRole('button', { name: /^撤销/ })).toBeDisabled()
})

test('narrow canvas keeps selection tools on one line and reaches nested branch choices', async ({
  page,
}) => {
  await page.setViewportSize({ width: 320, height: 800 })
  await page.goto(parallel)
  const toolbar = page.getByRole('toolbar', { name: '画布工具栏' })
  const fork = page.locator('.x6-node[data-cell-id="fork"]')
  await expect(fork).toBeVisible()
  const height = (await toolbar.boundingBox())!.height
  await fork.click()
  await button(page, '节点导航').click()
  expect((await toolbar.boundingBox())!.height).toBe(height)
  await button(page, '下游 2').click()
  await page.getByRole('menuitem', { name: /Left calculation/ }).click()
  await selected(page, 'left')
  await expect(page.locator('.studio-trail')).not.toBeVisible()
})
