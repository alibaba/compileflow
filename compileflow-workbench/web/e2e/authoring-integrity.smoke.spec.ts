import { expect, test } from '@playwright/test'

test('global search has one owner before and after opening the mobile drawer and resizing', async ({
  page,
}) => {
  await page.setViewportSize({ width: 390, height: 844 })
  await page.goto('/build')
  await expect(page.getByRole('button', { name: '打开导航菜单' })).toBeVisible()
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
  const commands = page.getByRole('dialog', { name: '更多操作', exact: true })
  await commands.getByRole('button', { name: '变量管理', exact: true }).click()
  await expect(commands).toBeHidden()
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

test('declared Wait event stays in sync with the canvas through edits and removal', async ({
  page,
}) => {
  await page.setViewportSize({ width: 1440, height: 900 })
  await page.goto('/build/designer?modelType=tbbpm')
  await expect(page.locator('.x6-graph')).toBeVisible()
  await page.locator('.drag-palette-item').filter({ hasText: '等待任务' }).first().click()
  const card = page.locator('.tbbpm-node-waittask')
  await expect(card).toHaveCount(1)
  await card.click()
  await page.getByRole('tab', { name: '等待属性', exact: true }).click()
  await page.getByRole('switch', { name: '限定事件名称', exact: true }).click()
  const event = page.getByRole('textbox', { name: '事件名称', exact: true })
  await event.fill('order.approved')
  await expect(card.locator('.node-kind')).toContainText('order.approved')
  await event.fill('order.rejected')
  await expect(card.locator('.node-kind')).toContainText('order.rejected')
  await expect(card).not.toContainText('order.approved')
  await page.getByRole('switch', { name: '限定事件名称', exact: true }).click()
  await expect(card).not.toContainText('order.rejected')
  await expect(event).toHaveCount(0)
})

test('outline reveals a readable node in a large flow without changing the flow model', async ({
  page,
}) => {
  await page.setViewportSize({ width: 1440, height: 900 })
  const count = 100
  const nodes = Array.from({ length: count }, (_, index) => {
    const row = Math.floor(index / 10)
    const column = row % 2 === 0 ? index % 10 : 9 - (index % 10)
    const geometry = `${80 + column * 260},${80 + row * 170},200,100`
    const tag = index === 0 ? 'start' : index === count - 1 ? 'end' : 'waitTask'
    const transition = index === count - 1 ? '' : `<transition to="task_${index + 1}"/>`
    const event = tag === 'waitTask' ? ' event="approved"' : ''
    return `<${tag} id="task_${index}" name="Task ${index}" g="${geometry}"${event}>${transition}</${tag}>`
  })
  const definition = `<bpm code="large_flow" name="Large workflow">${nodes.join('')}</bpm>`
  const now = Date.now()
  await page.goto('/build')
  await page.locator('input[type="file"][accept=".json"]').setInputFiles({
    name: 'large-flow.json',
    mimeType: 'application/json',
    buffer: Buffer.from(
      JSON.stringify({
        formatVersion: 1,
        workbenchVersion: '2.0.0',
        exportedAt: now,
        processes: [
          {
            id: 'large-flow',
            code: 'large_flow',
            name: 'Large workflow',
            type: 'TBBPM',
            definition,
            createdAt: now,
            updatedAt: now,
          },
        ],
        snapshots: [],
        templates: [],
      })
    ),
  })
  await page.getByRole('button', { name: /打开 Large workflow|Open Large workflow/ }).click()
  await expect(page.locator('.x6-node')).toHaveCount(count)
  await expect(page.locator('.x6-edge')).toHaveCount(count - 1)
  const target = page.locator('.x6-node[data-cell-id="task_98"]')
  await expect.poll(async () => (await target.boundingBox())?.width ?? 0).toBeLessThan(100)
  await page
    .locator('.studio-explorer-tabs')
    .getByRole('button', { name: '大纲', exact: true })
    .click()
  const outline = page.locator('.studio-outline')
  await outline.getByRole('textbox').fill('task_98')
  await outline.getByRole('button', { name: /Task 98/ }).click()
  await expect(page.locator('.studio-node-summary')).toContainText('task_98')
  await expect.poll(async () => (await target.boundingBox())?.width ?? 0).toBeGreaterThan(150)
  const viewport = page.locator('.x6-graph-scroller')
  await expect
    .poll(async () => {
      const [node, canvas] = await Promise.all([target.boundingBox(), viewport.boundingBox()])
      if (!node || !canvas) return false
      return (
        node.x >= canvas.x &&
        node.y >= canvas.y &&
        node.x + node.width <= canvas.x + canvas.width &&
        node.y + node.height <= canvas.y + canvas.height
      )
    })
    .toBe(true)
  await expect(page.locator('.modified-indicator')).toHaveCount(0)
  await expect(page.locator('.x6-node')).toHaveCount(count)
  await expect(page.locator('.x6-edge')).toHaveCount(count - 1)
})

test('large workflow search opens the exact node and preserves edits through history and reload', async ({
  page,
}, testInfo) => {
  test.setTimeout(120_000)
  await page.setViewportSize({ width: 1440, height: 900 })
  const count = 500
  const nodes = Array.from({ length: count }, (_, index) => {
    const tag = index === 0 ? 'start' : index === count - 1 ? 'end' : 'waitTask'
    const geometry = `${60 + (index % 20) * 200},${80 + Math.floor(index / 20) * 110},140,48`
    const event = tag === 'waitTask' ? ' event="approved"' : ''
    const transition = index === count - 1 ? '' : `<transition to="task_${index + 1}"/>`
    return `<${tag} id="task_${index}" name="Task ${index}" g="${geometry}"${event}>${transition}</${tag}>`
  })
  const definition = `<bpm code="large_search" name="Large search workflow">${nodes.join('')}</bpm>`
  const now = Date.now()
  await page.goto('/build')
  await page.locator('input[type="file"][accept=".json"]').setInputFiles({
    name: 'large-search.json',
    mimeType: 'application/json',
    buffer: Buffer.from(
      JSON.stringify({
        formatVersion: 1,
        workbenchVersion: '2.0.0',
        exportedAt: now,
        processes: [
          {
            id: 'large-search',
            code: 'large_search',
            name: 'Large search workflow',
            type: 'TBBPM',
            definition,
            createdAt: now,
            updatedAt: now,
          },
        ],
        snapshots: [],
        templates: [],
      })
    ),
  })
  const started = Date.now()
  await page.getByRole('button', { name: '打开 Large search workflow', exact: true }).click()
  await expect(page.locator('.x6-node')).toHaveCount(count, { timeout: 60_000 })
  await expect(page.locator('.x6-edge')).toHaveCount(count - 1)
  const importMs = Date.now() - started
  const stableUrl = page.url()
  const summary = page.locator('.studio-node-summary')
  const searchCommand = page.getByRole('button', { name: '搜索节点（Ctrl+F）', exact: true })
  const dialog = page.getByRole('dialog').filter({ hasText: '搜索节点' })
  const search = dialog.getByRole('searchbox', { name: '搜索节点' })
  const results = dialog.locator('.node-search-result-item')
  const openSearch = async () => {
    if (!(await searchCommand.isVisible())) {
      await page.locator('.header-more-btn').click()
    }
    await searchCommand.click()
    await expect(search).toBeFocused()
  }

  await openSearch()
  const searchStarted = Date.now()
  await search.fill('Task')
  await expect(results).toHaveCount(60)
  const searchMs = Date.now() - searchStarted
  await search.press('Enter')
  await expect(dialog).toBeVisible()
  await expect(search).toBeFocused()
  await search.press('ArrowDown')
  await expect(results.first()).toBeFocused()
  await search.fill('task_49')
  await expect(results).toHaveCount(11)
  await search.press('Enter')
  await expect(dialog).toBeHidden()
  await expect(summary).toBeVisible()
  await expect(summary).toContainText('task_49')
  await expect(page.locator('.modified-indicator')).toHaveCount(0)

  await page.getByRole('button', { name: '收起属性面板', exact: true }).click()
  await expect(summary).toBeHidden()
  await openSearch()
  await search.fill('task_498')
  await expect(results).toHaveCount(1)
  await search.press('Enter')
  await expect(dialog).toBeHidden()
  await expect(summary).toBeVisible()
  await expect(summary).toContainText('task_498')
  const name = summary.getByRole('textbox', { name: '节点名称', exact: true })
  await name.fill('Verified task 498')
  const node = page.locator('.x6-node[data-cell-id="task_498"]')
  await expect(node).toContainText('Verified task 498')
  await name.press('Tab')
  await page.getByRole('button', { name: /^撤销（/ }).click()
  await expect(node).toContainText('Task 498')
  await page.getByRole('button', { name: /^重做（/ }).click()
  await expect(node).toContainText('Verified task 498')

  await page.setViewportSize({ width: 390, height: 844 })
  await openSearch()
  await search.fill('task_497')
  await expect(results).toHaveCount(1)
  await results.first().click()
  await expect(dialog).toBeHidden()
  await expect(summary).toBeVisible()
  await expect(summary).toContainText('task_497')
  expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(391)
  await page.setViewportSize({ width: 1440, height: 900 })
  await page.getByRole('button', { name: /^保存/ }).click()
  await expect(page.getByRole('button', { name: '已保存', exact: true })).toBeVisible()
  await page.reload()
  await expect(page).toHaveURL(stableUrl)
  await expect(page.locator('.x6-node')).toHaveCount(count, { timeout: 60_000 })
  await expect(page.locator('.x6-edge')).toHaveCount(count - 1)
  await openSearch()
  await search.fill('task_498')
  await search.press('Enter')
  await expect(summary).toContainText('task_498')
  await expect(name).toHaveValue('Verified task 498')
  await expect(page.locator('.modified-indicator')).toHaveCount(0)
  await testInfo.attach('large-search-measurements', {
    body: JSON.stringify({ nodes: count, edges: count - 1, importMs, searchMs }),
    contentType: 'application/json',
  })
})

for (const modelType of ['tbbpm', 'bpmn'] as const) {
  test.describe(`compact ${modelType} touch commands`, () => {
    test.use({ hasTouch: true, reducedMotion: 'reduce' })

    test('all groups stay reachable and commands retain ownership at 320px and 390px', async ({
      page,
    }, testInfo) => {
      await page.setViewportSize({ width: 320, height: 605 })
      await page.goto(`/build/designer?modelType=${modelType}&source=new`)
      await expect(page.locator('.x6-graph')).toBeVisible()
      const trigger = page.getByRole('button', { name: '更多操作', exact: true })
      const commands = page.getByRole('dialog', { name: '更多操作', exact: true })
      await trigger.tap()
      await expect(commands).toBeVisible()
      await expect(commands).not.toHaveClass(/ant-zoom-(?:appear|enter)/)
      await expect(commands.getByRole('heading', { name: '编辑', exact: true })).toBeVisible()
      await expect(commands.getByRole('heading', { name: '工具', exact: true })).toBeVisible()
      await expect(commands.getByRole('heading', { name: '导入和导出', exact: true })).toBeVisible()
      await expect(commands.getByRole('heading', { name: '流程操作', exact: true })).toBeVisible()
      await expect(commands.getByRole('button', { name: '变量管理', exact: true })).toBeEnabled()
      await expect(commands.getByRole('button', { name: '导出 XML', exact: true })).toBeEnabled()
      await expect
        .poll(() =>
          commands.evaluate((el) => {
            const body = el.querySelector('.ant-modal-body')!
            const rect = el.getBoundingClientRect()
            return (
              rect.left >= -1 &&
              rect.right <= innerWidth + 1 &&
              body.scrollWidth <= body.clientWidth + 1
            )
          })
        )
        .toBe(true)
      await commands.getByRole('button', { name: '变量管理', exact: true }).tap()
      const variables = page.getByRole('dialog', { name: '流程变量', exact: true })
      await expect(variables).toBeVisible()
      await expect(commands).toBeHidden()
      await variables.getByRole('button', { name: /关\s*闭/ }).tap()
      await expect(variables).toBeHidden()

      await page.setViewportSize({ width: 390, height: 844 })
      await trigger.tap()
      await expect(commands).toBeVisible()
      await expect(commands).not.toHaveClass(/ant-zoom-(?:appear|enter)/)
      await commands.screenshot({
        path: testInfo.outputPath('compact-commands.png'),
        animations: 'disabled',
      })
      await page.keyboard.press('Escape')
      await expect(commands).toBeHidden()
      await expect(trigger).toBeFocused()

      await trigger.tap()
      const download = page.waitForEvent('download')
      await commands.getByRole('button', { name: '导出 XML', exact: true }).tap()
      expect((await download).suggestedFilename()).toMatch(/\.(xml|bpm|bpmn)$/i)
      await expect(commands).toBeHidden()
      await trigger.tap()
      await page.setViewportSize({ width: 1440, height: 900 })
      await expect(commands).toHaveCount(0)
      await trigger.click()
      await expect(page.getByRole('menuitem', { name: /导出 XML/ })).toBeVisible()
    })
  })
}
